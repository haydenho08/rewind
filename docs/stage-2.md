# Stage 2: client-side prediction + server reconciliation

> Goal: your own player responds instantly, without giving the client any authority.
> Gambetta parts 2 and 3. Valve calls the first half "input prediction".

## What we built

| Piece | Where | Why |
|---|---|---|
| `step()` (TypeScript) | `client/src/sim/movement.ts` | A line-by-line port of `Movement.java`, so the client can run the server's rules. |
| Shared test vectors | `shared/test-vectors/movement.json` | 24 input sequences × 45 ticks with expected positions. Java and TS must both match them bit for bit. |
| `Predictor` | `client/src/prediction.ts` | Pure class: applies inputs locally, reconciles with snapshots. |
| Netcode toggles + server ghost | debug panel | Turn each technique off to feel what it does. The ghost (dashed red) shows the server's position for you. |
| Refused-input counters | `stats` message | Server-wide counts of rate-limited and stale inputs. Each one causes a misprediction. |

The server didn't change: Stage 1 already sent everything reconciliation needs (the per-player `seq` ack).

## The algorithm

Every input tick (30 Hz):
```
cmd = {seq: ++seq, keys}
send(cmd)
pending.push(cmd)
predicted = step(predicted, cmd.keys)          // prediction: don't wait
```
On every snapshot (my entry has `x, y` and `seq` = the last input the server applied):
```
drop pending inputs with seq <= ack            // the server has them baked in
state = server position                        // rewind to authoritative state
for cmd in pending: state = step(state, cmd)   // replay what the server hasn't seen
predicted = state                              // reconciliation
```
If the server processed the same inputs we did, the replay lands exactly where we already
were, and nothing visibly changes. If it didn't (an input was lost or refused), we adopt the
server's version of the past, with our newer inputs replayed on top.

## Concepts, and the interview questions they answer

### 1. "Why is prediction safe? Isn't the client now authoritative?"
No. The client only *guesses* what the server will compute, and the server still runs every
rule. A cheating client can predict whatever it likes on its own screen, and the next
snapshot overwrites it. Prediction is purely a display technique. The server still receives
only inputs.

### 2. "Why do you need reconciliation? Why not just accept the server state?"
Because the server state is always about **one RTT old**. At 150 ms the snapshot reflects
inputs up to about 5 ticks ago. Overwriting your position with it throws away those 5
in-flight inputs. Turn off **Server reconciliation** to see this. Measured: without it, the
player snapped back 61 times in a 6-keypress test. One test (`without reconciliation...`)
proves the subtler effect: at constant speed there's no visible snap, but you're drawn
exactly 5 steps (one RTT) behind, so prediction hides nothing.

### 3. Determinism: "How do you make sure the client and server agree?"
- Same rule in both languages, translated line by line: same operations, in the same
  order, on IEEE-754 doubles.
- A fixed timestep (each input = exactly 1/30 s), so no variable `dt` enters the
  calculation.
- No randomness, clocks or hidden state inside `step()`.
- **Proved by tests, not by hope:** `MovementVectorsTest` (Java) and `movement.test.ts` (TS)
  replay the same 1,080 steps and compare with `Object.is` / `doubleToRawLongBits`. There's no
  tolerance.

**Interview story:** I checked that the test can actually fail. Replacing `1/Math.sqrt(2)`
with JavaScript's `Math.SQRT1_2` (mathematically the same constant) failed 3 cases:
`0.7071067811865475` vs `0.7071067811865476`, a 1-ULP (last-bit) difference. Without the
test, that would have caused a tiny correction on every diagonal move. Regrouping
`a*b*c` as `a*(b*c)` happened *not* to change any bits for our constants. That's luck, and
exactly why the test exists.

Why this matters: an exact match means **every correction is a real event** (a lost or refused
input), not floating-point noise. That makes the corrections counter a diagnostic tool.

### 4. "What causes mispredictions, and how do you debug them?"
Measured under "Typical" (150 ms RTT, ±10 ms jitter, 1% loss), 20 s of movement:

| Simulator dropped these input messages | Client corrections (in steps) | Server refused |
|---|---|---|
| seq 120, 223, 261, 279, 437, 508 | 6 corrections, each exactly 1 step, each at the next ack | 0 |

That's a one-to-one match, and afterwards the predicted position **equals** the server's.
Two more causes show up in the overlay's "Server refused inputs" row:
- **Rate-limited:** inputs arriving in a burst (for example after the browser stalls a
  background tab) can exceed the token bucket.
- **Stale:** browser timers aren't exact, so two inputs can be sent only ~19 ms apart. With
  ±10 ms of simulated jitter on each, they can arrive swapped. The server applies the newer
  one, then rejects the older as stale (seq ≤ last processed). This can't happen over a real
  WebSocket, since TCP keeps order, but it can over UDP.
  **Valve's fix:** every packet also carries the previous few commands (`cl_cmdbackup`), so
  one lost or late packet doesn't lose an input. That's a possible next improvement.

### 5. Measured: input latency
Time from keypress to your player moving on screen, at 150 ms simulated RTT:

| Mode | Keypress → movement |
|---|---|
| Naive (Stage 1) | ~207 ms median (16 trials) |
| Prediction + reconciliation | **0–32 ms, median 16 ms** (instrumented: keydown → first predicted step) |

The remaining 0–33 ms is waiting for the next 30 Hz input sample. You could apply input on
the keydown itself, but then the client would simulate partial ticks the server never runs.
Sampling once per tick keeps one input = one tick, which is what makes replay exact.

Measurement lesson: my first harness reported a 46 ms median, because it rested a fixed time
between trials. That locked every trial to the same point in the 33 ms input cycle.
Randomizing the rest, and timestamping inside `applyLocalInput`, gave the true number.

### 6. "What does the client keep in memory?"
`pending` holds the unacknowledged inputs, about RTT × 30/s of them (6 at 150 ms, as the
overlay shows). It's capped at 256 (about 8.5 s) so a stalled server can't make it grow
forever. Each snapshot drops the acknowledged ones from the front.

## Tests (`npm test` in `client/`)
`prediction.test.ts` runs the Predictor against a tiny fake server with tick-level delays
and drop rules:
- moves on the same tick as the keypress, before the server has seen the input
- replays inputs sent before the first server state arrived
- **zero corrections and an exact match** over 300 ticks at 150 ms RTT
- the pending count equals the inputs in flight
- one lost input gives exactly one one-step correction, then an exact match again
- 20% random loss still converges exactly
- wall clamping agrees (no corrections while pushing into a wall)
- a stale, out-of-order snapshot is ignored
- without reconciliation the player lags one RTT behind
- the pending buffer is capped

## Things to try
1. Set **Typical (150 ms)**, then walk around with all toggles on. It feels local.
2. Turn on **Show server ghost**: the dashed circle trails you by about RTT × speed (about
   35 units at 150 ms).
3. Turn **reconciliation** off and tap a key: you jump, then snap back.
4. Turn **prediction** off: you're back to Stage 1's delay of about 200 ms.
5. Open a second window. The *other* player still stutters at 30 Hz and freezes under jitter.
   That's the Stage 3 problem.

## Known simplifications
- Your own player moves in 30 Hz steps (the predicted position changes once per input
  tick), while the screen renders at 60 FPS. Smoothing your own rendering between ticks is
  cosmetic and left for later.
- Corrections snap instantly. Games often blend a correction over ~100 ms. With exact
  determinism, our corrections are rare and small (one step, 7.3 units).
- Prediction covers movement only. Stage 4 decides what to predict for shooting.
