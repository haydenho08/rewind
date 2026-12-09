# Stage 4: shooting and lag compensation

> Goal: a shot that looks like a hit on your screen is a hit, at any ping, without letting
> anyone shoot people seconds after they moved away.
> Valve's "Lag Compensation" (Source Multiplayer Networking); Gambetta part 4.

## What we built

| Piece | Where | Why |
|---|---|---|
| `Hitscan` | `sim/.../Hitscan.java` (+ `client/src/sim/hitscan.ts`) | Ray vs circle, nearest hit within range. Pure math. |
| Combat rules | `sim/.../PlayerState.java`, `World.java` | 100 HP, 25 damage, 5 shots/s, 2 s respawn, kills and deaths. |
| `LagCompensator` | `server/.../game/LagCompensator.java` | 1 s of position history; rewinds targets to the tick the shooter saw. |
| Shot resolution | `GameLoop.resolveShot` | Shooter fires from the present, targets come from the past. |
| `ShotEvent` | in each snapshot | Tracers for everyone, and the server's verdict for the shooter. |
| Client | `main.ts`, `render.ts`, `input.ts` | Mouse aim, fire, predicted tracers, HP bars, scoreboard, death banner. |
| Hit judgement view | "Show hit judgement" toggle | Red = where you saw the victim, blue = server's rewound hitbox, grey = where the victim really was. |
| Bots | `npm run bot -- 2 --shoot` | Bots that shoot back (with deliberate aim error). |

## The problem

Put Stages 2 and 3 together and every frame shows **two timelines**:
- **You** are in the predicted present (Stage 2).
- **Everyone else** is about `RTT/2 + interpolation delay` in the past (Stage 3).

When you fire at someone, your shot reaches the server about `RTT/2` later. By then, on the
server, your target is `RTT + interpolation delay` ahead of where you saw them. At 150 ms RTT
that's about 250 ms, or 55 units at our speed: more than three body widths. If the server
tests the shot against present positions, you have to lead every target by an amount that
depends on your ping. Hitscan stops feeling instant.

## The fix: rewind the targets

1. The server records where every player was at the end of each tick. These are the same
   positions it put in that tick's snapshot. They go in a ring buffer of 32 ticks (about 1 s).
2. Every shot command carries `view`: the fractional render tick the client was drawing
   other players at when you clicked. Valve's usercmd carries the same idea as `tick_count`
   plus the client's interpolation amount.
3. The server rebuilds the targets at `view`, blending the two recorded ticks around it with
   **the same linear interpolation formula the client used**, and traces the ray against
   them.
4. The **shooter is not rewound.** They fire from their present position, which the client
   predicted exactly (Stage 2), so that also matches their screen.

Because the client and the server do the same arithmetic on the same numbers, the server's
hitbox doesn't just come close to what you saw. In every measured hit it was **exactly** the
same: 0.000 units of error.

## Measured (browser, auto-aimer firing at the drawn position of a walking bot)

An auto-aimer stands in for a perfect human: every frame it puts the cursor on the bot's
centre as drawn, and holds the trigger. So every shot looks like a hit on screen, and the only
question is whether the server agrees.

| Network | Lag compensation | Shots at a living target that hit | Hitbox error (your view vs server) | Avg rewind | Victim had moved on by |
|---|---|---|---|---|---|
| Typical (150 ms, ±10, 1%) | **on** | **31 / 32 (97%)**, the one miss was a miss on screen too | **0.000** units | 278 ms | 61 units (max 76) |
| Typical | off | **18 / 55 (33%)**, though the screen showed a hit on 49 of 59 shots | n/a | none | n/a |
| Bad Wi-Fi (250 ms, ±60, 5%), 150 ms delay | **on** | 30 / 36, every miss a miss on screen too | **0.000** units | 375 ms (max 409) | 70 units |

*Why "living target":* in the first run, 7 of 39 shots disagreed with the screen. All 7 hit a
bot that was **already down on the server**: I had killed it, but the news hadn't reached me
yet (it takes about one RTT), so I kept shooting at what was still on my screen. That's
inherent: the client learns about a kill an RTT late, which is also why games add "kill
confirmed" sounds only on the server's word.

**With lag compensation off,** hits only landed when the bot paused on its route or walked
straight towards or away from me. That is exactly the "lead your targets by your ping"
problem.

## The trade-off (the interview question)

### "Isn't lag compensation unfair to the victim?"
Yes, and it's a deliberate choice. Lag compensation **moves the unfairness from the shooter
to the victim**:
- **Shooter:** what you see is what you hit.
- **Victim:** you get hit where you *were* about 280 ms ago. On your own screen you may
  already have reached cover. That's the famous **"I got shot around the corner"**.

We measured how big that is: at the moment of the hit, the victim had really moved on by
**61 units on average (about 4 body radii) at Typical, and 70 at Bad Wi-Fi.** With walls, that
gap is exactly how far behind a corner you can be when you die.

Why favour the shooter? Shooting is the action players notice and judge ("I clearly hit
him!"). Being hit slightly late is less obvious, and the victim can't easily tell. Valve,
Overwatch ("favor the shooter") and most shooters make this choice.

### "So a 1000 ms player can hit me a second after I moved?"
No: the rewind is **capped at 500 ms** (`MAX_REWIND_TICKS = 15`, Valve's `sv_maxunlag`). A
client claiming an older view is clamped to the oldest allowed moment, so a very high-ping
player starts having to lead targets again. The cap bounds how much unfairness one player's
bad connection can push onto everyone else.

### "Can't a cheater lie about `view`?"
Yes, within the window. A cheater can claim whichever moment in the last 500 ms makes the shot
hit ("backtrack" cheats exist in real games). The clamp limits the damage; detecting it would
mean comparing claimed views with the player's measured latency over time. Noted as a known
limitation.

## Other design decisions

- **Hitscan, not projectiles.** Hitscan resolves instantly, so the only question is *where
  were the targets*: the purest case for lag compensation. Slow projectiles are simulated on
  the server over time and need different tricks.
- **The client tells the server what it saw**, instead of the server guessing from ping.
  The render tick is exactly what was on screen. A ping estimate would be off by jitter and
  by the client's clock estimate.
- **Who can be hit:** only players alive **at the view time** (you can't hit someone who was
  already down on your screen) **and alive now** (if they died this tick, the shot carries on
  to whoever is behind them). The 2 s respawn is longer than the 500 ms rewind cap, so a
  shot can never reach back to someone's previous life.
- **Fire rate in commands, not seqs or ticks.** Counted in commands the server applied:
  - A cheater could skip seq numbers.
  - The input jitter buffer sometimes applies two commands in one tick, so counting ticks
    would randomly reject honest shots.

  The client runs the same count, so it only draws a tracer when the server will fire too.
- **Deterministic tie-break:** shots resolve in player-id order. If two players kill each other
  in the same tick, the lower id's shot lands first.
- **Death and respawn in prediction:** they're server decisions the client can't predict. The
  client snaps to the server and doesn't count it as a misprediction. Inputs still pending at
  respawn are replayed from the spawn point, because the server will apply them after it.
- **Other players' tracers are delayed** until render time reaches the tick they were fired
  in, so they line up with the (interpolated) shooter.
- **Events vs state:** shots are events (lost with their snapshot, and that's fine: a missing
  tracer is cosmetic). Health is state, so it's correct again in the next snapshot. Stage 5's
  delta snapshots will have to keep this distinction.

## A finding, and its fix: lost inputs lose shots

I fired 73 shots on Bad Wi-Fi, but the server reported only 47. Checking:
- 150 ms, ±10 ms, **0% loss**: 43 fired, 42 judged (the missing one was still in flight).
- Same but **5% loss** each way: 51 fired, **33** judged.

The cause is the fire cooldown, which counts commands the server *receives*:
- If one movement input in the 6-command window is lost, the server is one count behind the
  client, and it rejects the client's next shot.
- At 5% loss, that's about a 23% chance per shot, on top of the shot's own input being lost
  (5%) and the snapshot carrying the result being lost (5%).

That fits the 35% measured.

### The fix: input redundancy (Valve's `cl_cmdbackup`)

Every input message now carries the new command **plus the last 3 commands again**:
`{"t":"input","cmds":[{seq:41,...},{seq:42,...},{seq:43,...},{seq:44,...}]}`. If the message
carrying seq 42 is lost, the next message brings it along. A command is only really lost if
4 messages in a row are, which at 5% loss is about 1 in 160,000.

On the server, `Session.takeNewCommands` (on the Netty thread) keeps only seqs above the
highest it has accepted, so the game loop sees each command exactly once.

**The trap, and the interview question: "doesn't this open a speed hack?"** It would if the
rate limit stayed per *message*: a cheater could send 4 brand-new commands in every message
and move 4x faster. So the limit now has two token buckets:
- **New commands:** 32/s. Repeats are free.
- **Messages:** 32/s, so a flood of all-repeat messages can't burn CPU either.

`SessionRedundancyTest` checks the cheater case: 120 new commands/s offered, about 32/s
accepted. Refused commands aren't marked as seen, so an honest client whose burst was clipped
gets them in through the next message.

**Measured** (150 ms, ±10 ms, 5% loss each way; auto-aimer firing while my player strafes; 30 s
each):

| | Outgoing messages lost | Shots fired / judged by server | Prediction corrections |
|---|---|---|---|
| Redundancy **on** | 59 | **63 / 59** | **0** |
| Redundancy off | 40 | 65 / 50 | 38 |

With redundancy on, the 4 shots still missing are the expected share of results lost with
their snapshot on the way back (5%), plus ones still in flight. Shots themselves are no
longer lost. The same fix removes Stage 2's corrections under loss: every lost input used to
be one misprediction.

**The cost:** uploads grow from about 1.4 KB/s to 3.4 KB/s of JSON payload (movement-only
commands). That's small next to the ~5.5 KB/s of snapshots coming down, and Stage 5's binary
protocol shrinks both. A toggle ("Input redundancy") in the Netcode panel lets you compare.

## Tests

- **Sim (Java):**
  - `HitscanTest`: near-side hit, tangent, miss, behind, inside, nearest, range, and a 1.5° vs
    2.5° aim error at 500 units.
  - `CombatTest`: 5 shots/s; skipped seqs don't speed up firing; 4 hits = elimination and
    score; dead players don't move or shoot but are still acked; respawn after 2 s elsewhere.
- **Server:**
  - `LagCompensatorTest`: exact tick; fractional blend; clamp; bounded history; down and
    not-yet-joined players excluded.
  - `LagCompensationGameLoopTest`, through the real loop:
    - Aiming at what you saw 8 ticks ago hits with rewind. The rewound hitbox equals the
      shooter's view exactly, and the victim had moved more than 8 steps.
    - The same shot without `view` misses.
    - A 600 ms-old view is clamped to 500 ms and misses.
    - 4 hits eliminate, score, and respawn.
  - Parser: hostile shots (bad `aim`, bad `view`, unknown bits) and hostile `cmds` arrays
    (missing, empty, 5 commands, not increasing); a worst-case 4-shot message fits in 512 chars.
  - `SessionRedundancyTest`: repeats accepted once; a lost message recovered from the next;
    4-new-per-message is capped at the command rate; refused commands get in later.
- **Client:** hitscan port (same cases as Java); death and respawn in the Predictor.

## Things to try

1. Run `npm run bot -- 2` in `client/`, join, set **Typical**, and shoot the bots. Then turn
   **Lag compensation** off and try again: you'll have to aim ahead of them.
2. Keep **Show hit judgement** on: after each hit, red (you) and blue (server) overlap
   exactly, and the grey circle shows where the victim really was. The gap is the "around the
   corner" distance.
3. Run `npm run bot -- 2 --shoot` to be on the receiving end: on Bad Wi-Fi, watch yourself
   get hit after you thought you'd dodged.

## Known simplifications

- No walls yet, so "around the corner" shows up as "after I dodged sideways". The measured
  gap is the same.
- The rewind uses the shooter's claimed view without checking it against their latency.
- Shots aren't predicted to deal damage on the client (no client-side blood or kill), only
  the tracer. Damage waits for the server, as in Valve's default.
- Measured with an auto-aimer, from a background browser tab driven by a 60 Hz timer
  (`requestAnimationFrame` is paused in hidden tabs). Real players miss more, but the question
  measured, *does the server agree with the screen*, doesn't depend on aim.
