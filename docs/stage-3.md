# Stage 3: entity interpolation

> Goal: other players move smoothly, even though snapshots arrive 30 times a second,
> unevenly, sometimes late and sometimes not at all.
> Gambetta part 3; Valve's "entity interpolation" (`cl_interp`, default 100 ms).

## What we built

| Piece | Where | Why |
|---|---|---|
| `EntityInterpolator` | `client/src/interp/interpolation.ts` | Per-player snapshot buffers; draws others at `now - delay`, blended. |
| `ServerClock` | `client/src/interp/clock.ts` | Estimates "which server tick is it now?" from snapshot arrival times. |
| `InputBuffer` | `server/.../game/InputBuffer.java` | **Server-side** jitter buffer: each player consumes one input per tick at a steady pace. |
| Bot | `client/scripts/bot.mjs` (`npm run bot -- 2`) | Headless players walking a square, so there's something to watch. |
| Toggles | debug panel | Interpolation on/off, extrapolation on/off, delay slider 0–300 ms, ghosts for everyone. |

## The idea

The screen draws at 60+ FPS, snapshots come at 30 Hz, and jitter makes them uneven. Drawing the
newest snapshot as-is looks choppy, and it freezes whenever a snapshot is late. So we draw
other players **in the past**, at `renderTick = estimatedServerTick(now) - delay`. There we
already hold snapshots on both sides, and we blend between them:

```
snapshots:   10        11        12      (13 lost)      14
             |---------|---------|---------------------|
                            ^ renderTick = 11.4  → 40% of the way from 11 to 12
```
- **Missing snapshot:** interpolate straight across the gap (12 → 14).
- **Late or out-of-order snapshot:** insert it in tick order. It's still useful if it's
  ahead of render time. Under Bad Wi-Fi, 128 late snapshots were used in 8 s.
- **Buffer runs dry:** extrapolate along the last velocity for up to 100 ms (dead
  reckoning), then hold still. Extrapolation is a guess, so it's capped.
- **Joins and leaves:** a new player appears when render time reaches their first snapshot.
  A player who left disappears when render time passes their last snapshot, and isn't
  extrapolated off into the distance.

Each frame now shows **two timelines**: your own player in the predicted *present*
(Stage 2), and everyone else in the interpolated *past*. Stage 4's lag compensation exists to
reconcile those two timelines when you shoot.

## Concepts, and the interview questions they answer

### 1. "Why render other players in the past? Isn't that adding lag?"
Yes, on purpose: about 100 ms of display delay, in exchange for smooth motion. You can't
predict other players the way you predict yourself, because you don't have their inputs.
The choice is between *guessing* (extrapolation: smooth until they change direction, then
it snaps) and *waiting a little* (interpolation: always correct, just slightly old). Valve
and Gambetta both default to waiting. The ghosts (dashed outlines) make the delay visible:
each bot's ghost walks about 100 ms ahead of its circle.

### 2. "How do you choose the interpolation delay?"
It must cover the gap between snapshots (33 ms) plus the jitter, and ideally a lost
snapshot or two. Valve's rule of thumb is `cl_interp_ratio` × update interval. Measured
here under Bad Wi-Fi (±60 ms jitter, 5% loss):

| Delay | Frames extrapolated | Frames held |
|---|---|---|
| 100 ms | 26.5% | 0% |
| 150 ms | 0.3% | 0% |
| 200 ms | 0.1% | 0% |

That's the trade-off: more delay means fewer guesses, but other players are drawn further in
the past (worse for aiming in Stage 4). Under Typical conditions, 100 ms needs essentially no
extrapolation (0.2% of frames).

*An unexplained data point:* one 200 ms run showed 4.4% held frames. Two reruns, with page
stalls instrumented, showed 0% (the longest stall was 31 ms). The likeliest cause is a
one-off browser stall in the background pane, but that first run wasn't instrumented, so I
can't prove it.

### 3. "How does the client know what time it is on the server?"
It estimates it. Each snapshot gives one sample: `offset = arrivalTime - tick × 33.3 ms`.
`ServerClock` uses the **minimum offset over the last second** (the least-delayed packet),
the same idea NTP uses, and glides toward it.
- A single late packet can't move a minimum.
- A lasting latency increase raises the whole window, so the estimate follows within about
  1 s.

**Iteration story:** the first version only crept upwards slowly, so after switching from Off
to the Typical preset it extrapolated 53% → 9% → 5% → 0 → 2% of frames over about 4 s. The
windowed minimum gives 55% → 6% → 0 over about 2 s. The first second is inherent to a 1 s
window. A shorter window reacts faster but lets jitter move the estimate more.

### 4. The big finding: "the server was making the movement stutter"
With the network simulator **off**, interpolated bots still froze on 7.8% of frames. That
should have been 0%, so I measured the bot's movement **in the authoritative snapshots
themselves**. In 14 of 149 ticks the server had applied *zero* inputs for it, and in 5 ticks
*two*. The server applied "whatever arrived this tick", and arrival times jitter.
**Interpolation can only be as smooth as the data it's given.**

The fix is on the server: a per-player **input jitter buffer** (`InputBuffer`).
- Each tick, take one input.
- If none has arrived, the player waits that tick, but nothing is lost: the input is applied
  next tick, and from then on one spare input stays queued to absorb future jitter. The buffer
  settles at the depth that player's connection needs.
- If more than 2 are waiting, take two, so a burst can't add permanent delay.

The cost is up to 2 ticks (67 ms) of extra input delay. Prediction hides it on the player's
own screen.

**Debugging story:** after adding the buffer, the bot *still* starved on 8 ticks, so I looked
for a second cause. Node's `setInterval` drifts later after each run, so the bot sent only
~28.4 inputs/s against the server's 30 ticks/s. No buffer can fix a rate deficit. I changed
the bot to schedule against absolute deadlines (the same trick the server loop uses). Then a
*third* surprise: my re-measurement showed no improvement, because stopping the earlier bot
tasks had left the old `node` processes running. I was measuring an old bot with the same
name. After stopping those and measuring the right player id: **239 of 239 ticks applied
exactly one input.** (Real game clients have the same rate-matching problem. Overwatch, for
example, has the server tell clients to speed up or slow down their tick slightly.)

### 5. Measured: smoothness
A remote bot sampled at 60 Hz in the browser, frames where it's walking:

| Network | Raw snapshots: frozen frames / biggest jump | Interpolated: frozen frames / biggest jump |
|---|---|---|
| Off | 52% / 14.7 units | **0%** / 6.0 |
| Typical (150 ms, ±10, 1%) | 51% / 14.7 | **0%** / 6.4 |
| Bad Wi-Fi (250 ms, ±60, 5%) | 71% / 29.3 | **0%** / 9.1 (with 18.6% extrapolated at 100 ms) |

In the deterministic unit test (±20 ms jitter, 5% loss, 60 FPS):
- **Raw:** 57.3% of frames frozen, speed unevenness (coefficient of variation) 1.28.
- **Interpolated:** 0% frozen, unevenness 0.005, with 3 of 1,140 frames extrapolated (during
  runs of 2–3 consecutive lost snapshots).

The browser numbers have higher unevenness (0.1–0.3) because the measuring loop's own timer
jitters too, so frozen frames and biggest jump are the trustworthy metrics there.

## Tests (`npm test` in `client/`, `.\gradlew.bat build`)
- **Interpolation:** linear blend; lost snapshot; late snapshot inserted and used;
  duplicates; extrapolate-then-hold; extrapolation off; join visibility; leave removal; bounded
  memory.
- **Clock:** tracks the fastest arrivals under jitter; ignores one very late packet; adapts to a
  +75 ms latency jump within 1.5 s.
- **Smoothness:** raw vs interpolated on a jittery, lossy stream (numbers above).
- **InputBuffer (Java):** one per tick; a starve is not a loss; catch-up; duplicates and stale
  rejected; reordering fixed; bounded; and jittery arrivals turning into steady one-per-tick
  movement.

## Things to try
1. Run the bots with `npm run bot -- 2` in `client/`, join, and turn interpolation off and on.
2. Turn on **Show server ghosts**: the dashed outline is where the server says the bot is
   now. The solid circle trails it by your interpolation delay.
3. Bad Wi-Fi at 100 ms: watch "Remote frames … extrap" in the overlay. Raise the delay to
   150 ms and it drops to about 0.
4. Set the delay to 0 ms: interpolation becomes mostly extrapolation (guessing).

## Known simplifications
- The delay is a fixed slider. Adapting it to measured jitter is a natural next step.
- Your own player still steps at 30 Hz (no render smoothing of the predicted position).
- No server-to-client rate negotiation (time dilation); the bot and browser clients just keep
  accurate time.
