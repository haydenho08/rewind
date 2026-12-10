# Stage 5: performance and scale

> Goal: make the bandwidth bill small enough that a room of 32 costs each player about as much
> as a phone call's audio, run many rooms on one server, and *measure* how far it goes.
> Quake 3's snapshot delta compression; Valve's "Source Multiplayer Networking" (bandwidth);
> Netty's EventLoopGroup as the model for game threads.

## What we built

| Piece | Where | Why |
|---|---|---|
| Position quantization | `sim/.../Movement.java` (+ `movement.ts`) | The simulation snaps positions to 1/32 unit, so 16-bit wire positions are exact and prediction stays bit-identical. |
| Binary input | `server/.../protocol/InputCodec.java`, `client/src/net/codec.ts` | 26 bytes for 4 redundant commands (JSON: ~114). Strict decoder: length, ranges, ordering, no trailing bytes. |
| Binary delta snapshots | `SnapshotCodec.java`, `codec.ts` | Per-client 13-byte header + a body shared by everyone with the same baseline. Only what changed since the client's ack. |
| Snapshot history | `SnapshotHistory.java` | 64 ticks of the states we sent: delta baselines **and** lag compensation's rewind history (one source of truth). |
| Acks | `GameEvent.Ack`, `GameLoop.handleAck` | Every input says "I hold tick T"; the server deltas against T. |
| Rooms | `GameLoopGroup`, `RoomManager` | N game threads; each room pinned to one thread for life; lock-free seat reservation. |
| Load test | `loadtest/` (Java bot + `run-scenarios.ps1`) | Hundreds of headless bots that speak the real protocol and measure bandwidth, latency and server cost. |
| Protocol test vectors | `shared/test-vectors/protocol.json` | Java writes the bytes it sends; the TypeScript decoder and encoder must match them byte for byte. |

## Step 1: measure first

Before changing anything I measured the JSON protocol with 32 players in one room: **96 KB/s
per client** (2,919 bytes per snapshot, 30 snapshots a second). For 32 players that is 3 MB/s
of upload for the server, for one room. Most of it is field names (`"x":`, `"name":`),
decimal digits, and data that hasn't changed since the last snapshot.

Two separate wins are available, and they multiply:

1. **Encoding**: say the same thing in fewer bytes (binary, fixed-point).
2. **Delta compression**: don't say what the client already knows.

## Binary encoding

The trick that makes binary *exact* is in the simulation, not the codec: `Movement.step` now
rounds the new position to the nearest 1/32 unit (`POSITION_SCALE`). Every position the server
ever has is a multiple of 1/32, so `x * 32` is an integer below 65,536 and fits a `u16` with
nothing lost. Two consequences worth saying in an interview:

- **Prediction stays bit-identical.** The client's `movement.ts` does the same rounding, and
  Java's `Math.round` and JavaScript's `Math.round` agree (both round ties towards +∞). The
  shared movement vectors were regenerated and both languages still match them exactly.
- **Speed changed from 220 to 225** so a straight step is exactly 7.5 = 240/32 units. With 220
  a step was 7.333..., and rounding it every tick made straight-line speed depend on rounding.

Other choices:

- **Aim is a float32.** The client rounds its angle with `Math.fround` *before* drawing its
  predicted tracer, so client and server shoot along the identical angle. One catch:
  `fround(π)` is slightly *larger* than `Math.PI`, so the server's bound became `(float) π`.
- **`view` stays a float64**: lag compensation must rebuild exactly what the client drew, and
  the hitbox error stayed 0.000.
- **Only the hot path is binary.** `join`, `welcome`, `ping`, `stats` and `error` happen about
  once a second at most and stay JSON. Readable where it's cheap, compact where it matters.
- **Big-endian everywhere** (Java's `ByteBuffer` and JavaScript's `DataView` default), and
  every multi-byte field has a fixed size, so both decoders are a page each.

Result at 32 players, all of them moving every tick: a full binary snapshot is **553 bytes**
(was 2,919): **16.4 KB/s** per client, 5.9× less than JSON.

## Delta snapshots (the Quake 3 model)

Most of a snapshot repeats the previous one: names never change, health and score rarely, and
a standing player's position not at all. So send only the difference, *but against what?*

The naive answer, "against the previous snapshot", breaks the first time a snapshot is lost:
the next delta describes changes to something the client never received, and the client is
corrupted forever. (On TCP, snapshots aren't lost in transit, but our own server drops
snapshots for a slow client, and the network simulator drops them on purpose.)

Quake 3's answer, which we use: **delta against the last snapshot the client acknowledged.**

1. Every input message carries `ackTick`: the newest snapshot tick the client decoded.
2. The server keeps the last 64 snapshot states it sent (`SnapshotHistory`).
3. For each client, the baseline is the state at its acked tick, if still in history; otherwise
   (new client, or 2 s of silence) it gets a full snapshot, which is just a delta against the
   empty state, so there is one code path.
4. The client keeps the states it decoded, by tick, and applies each delta to the baseline the
   server names in the header.

Losing a snapshot now costs nothing: the client simply doesn't ack it, and the next deltas are
against an older tick it does have. A delta grows a little when its baseline is older (more
has changed) and that's all.

**Measured with the browser at 250 ms RTT ± 60 ms jitter and 10% loss, 20 s:** 0 undecodable
deltas, 0 full snapshots after the first, 0 prediction corrections, 39-byte average snapshots
(a few bots and me).

### Sharing work between clients

A delta body depends only on (current state, baseline), not on who receives it. Clients with
similar pings acked the same recent tick, so the server encodes **one body per distinct
baseline per tick** (a handful, not one per player) and wraps it with a 13-byte per-client
header (`Unpooled.wrappedBuffer(header, body)`: no copy). The header carries what is
genuinely per-client: the client's own input ack, which used to be a `seq` field on every
player record although only the owner needed it.

### What it buys

| 32 players in one room, all moving | Bytes per snapshot | Per client |
|---|---|---|
| JSON (Stage 4) | 2,919 | **96 KB/s** |
| Binary, full snapshots (`--no-ack`) | 553 | **16.4 KB/s** |
| Binary, delta snapshots | 182 | **5.5 KB/s** (17× less than JSON) |
| Binary, delta, everyone shooting | 146 | **4.4 KB/s** (dead players don't move) |

A delta for a moving player is 7 bytes: id (2), mask (1), x and y (4). Health, score and name
are only sent when they change. Bots are a worst case for deltas: they never stand still,
while real players often do.

## Rooms on a pool of game threads

Stage 1's rule was "one thread owns all game state". With rooms it becomes **one thread owns
each room**: a `GameLoopGroup` has N game threads (by default half the cores, the other half
left for Netty's I/O threads), and each room is pinned to one of them for its whole life.
A thread ticks its rooms one after another inside each 33 ms frame.

- **Why not one thread per room?** 64 rooms would mean 64 threads each waking 30 times a
  second, with 64 sets of context switches and 64 spin-waits for precise timing.
- **Why not a work-stealing pool that runs any room on any thread?** Then a room could run on
  two threads at once, or move between threads every tick, and we'd need locks or careful
  hand-offs. Pinning gives parallelism with zero shared mutable game state, which is the same
  reason Netty pins each channel to one event loop.

**Seats** are reserved on the Netty thread at `join` time (`RoomManager.reserveSeat`), with an
`AtomicInteger` per room, so a full room is refused immediately and two clients racing for the
last seat can't both get it (`RoomManagerTest` races 64 threads). A seat is given back on the
**game thread** when the player is actually removed, so a join that races a leave can never
over-fill the World. A client may ask for a room (`?room=3` in the URL, to play with friends);
otherwise it gets the lowest room with a free seat, and a new room opens when all are full.

## The load test

`loadtest/` is a headless Java client that links the server's own codecs, so it speaks the
exact protocol: binary inputs with the last 3 commands repeated, acks, its own snapshot
history for decoding deltas. One sender thread drives every bot at 30 Hz on absolute
deadlines; receiving happens on the HTTP client's threads. Bots wander (a new direction every
0.5 to 2 s) and, with `--shoot`, fire at the nearest living player as often as the cooldown
allows (5 shots/s).

It measures, on the client side: bytes per second per bot, snapshot rate and size, % full
snapshots, undecodable deltas, and **input-to-ack latency** (from sending a command to seeing
a snapshot whose header says it was applied). On the server side, from the per-room `stats`
message: tick time (average and max), achieved tick rate and the server process's CPU.

Machine: AMD Ryzen 7 8845HS (8 cores / 16 threads), Windows 11, JDK 21, everything on
localhost, bots and server on the same machine (so the bots' CPU competes with the server's,
and the CPU figure quoted is the server process only). 8 game threads.

Raw numbers: `loadtest/results.csv`. Each row is 5 s of warm-up, then 15 s measured.

### One room, growing (everyone shooting)

| Players in the room | Per player (down) | Snapshot | Room total out | Tick avg / max | Tick rate (min) | Server CPU | Input→ack p50 |
|---|---|---|---|---|---|---|---|
| 32 | 4.4 KB/s | 146 B | 142 KB/s | 1.35 / 6.6 ms | 29.7/s | 1.8% | 34 ms |
| 64 | 8.4 KB/s | 283 B | 541 KB/s | 1.76 / 7.1 ms | 29.8/s | 1.7% | 32 ms |
| 128 | 15.3 KB/s | 516 B | 1.9 MB/s | 3.48 / 87 ms | 29.7/s | 2.7% | 61 ms |
| 256 | 30.8 KB/s | 1,041 B | 7.7 MB/s | 5.60 / 95 ms | 28.6/s | 4.3% | 75 ms |

Upload per player stays at about **0.85 KB/s** in every row (26-to-40-byte inputs, 30 a second).

**What limits one room is bandwidth, not CPU.** Per-player download grows linearly with the
room (each delta mentions everyone who moved), so the room's total grows with the *square* of
its size: 256 players is 7.7 MB/s, about 65 Mbit/s, for one room. The game thread is still
fine at 256 (5.6 ms of a 33 ms budget, 4.3% of the machine). Tick-time spikes of ~90 ms
appear from 128 players; I haven't profiled them yet (the likely suspect is GC from per-tick
allocation of snapshot maps), but the achieved tick rate stays above 28.6/s.

### Many rooms of 32 (everyone shooting)

| Rooms × players | Players | Per player (down) | Tick avg / max (per room) | Tick rate (min room) | Server CPU | Input→ack p50 |
|---|---|---|---|---|---|---|
| 1 × 32 | 32 | 4.4 KB/s | 1.35 / 6.6 ms | 29.7/s | 1.8% | 34 ms |
| 4 × 32 | 128 | 4.4 KB/s | 0.90 / 3.7 ms | 29.7/s | 2.1% | 35 ms |
| 8 × 32 | 256 | 4.5 KB/s | 0.89 / 9.9 ms | 29.6/s | 4.3% | 65 ms |
| 16 × 32 | 512 | 4.4 KB/s | 0.52 / 4.2 ms | 29.5/s | 6.3% | 51 ms |

**Sharding by room scales flat**: each room costs well under 1 ms per tick no matter how many
others run, because rooms share nothing. 512 players used 6.3% of the machine, so this test
didn't find the server's ceiling. With 8 game threads each able to fit ~30 rooms in its 33 ms
budget, `MAX_ROOMS` (64) and the network would run out first. An honest caveat: the bots ran
on the same laptop and compete for the same cores, so these are lower bounds for the server.

Input→ack latency (send a command, see a snapshot that applied it) is about one tick of
jitter buffer plus up to one tick of waiting: 30–75 ms on localhost. Its p99 was noisy (65 ms
to 630 ms between runs) because the bots, the server and Windows share one machine; I quote p50.

## A finding: my own measurement code stalled every room

The first run of the multi-room scenarios looked terrible: each room's tick took about 1 ms,
yet the achieved tick rate fell to 21.6/s with 4 rooms, 19.4/s with 8, and **0.7/s with 16**.
The server log showed every game thread "falling 1.1 s behind" **at the same moment**, once a
second.

Something shared, once a second, outside the timed part of the tick: the stats code, which
asked JMX for the process's CPU load (`getProcessCpuLoad()`). Timed on its own on Windows, that
call takes **55–90 ms** (787 ms the first time), and concurrent calls are serialized: 16 threads
asking at once took **1,145 ms**, which matches the stall exactly. So 16 rooms finishing their
stats window together stalled every game thread for over a second.

Two fixes, and the general lessons:

1. **Nothing slow or locking runs on a game thread.** A `cpu-sampler` daemon thread now reads
   `getProcessCpuTime()` (about 1 µs) once a second and publishes CPU % in a `volatile`; rooms
   only read it. This is the Stage 1 rule ("ticks never block") applied to my own metrics.
2. **Time the whole thing.** The tick timer stopped *before* the stats code, so the stall was
   invisible in "tick time". `runTick` now times everything a room does per tick.

The tables above are from the rerun after the fix. (Kill messages also moved from `info` to
`debug` logging: console output is I/O, and kills are frequent under load.) Interview version:
"how did you find a performance bug?" A metric that disagreed with another (fast ticks, slow
tick rate), a log line that showed it was simultaneous across threads, a hypothesis, and a
microbenchmark that confirmed it before changing anything.

## Interview questions this stage answers

- **"How would you reduce bandwidth?"** Measure first. Then encoding (binary, fixed point,
  bit masks) and delta compression, which multiply. Name what's left: interest management
  (only send players near you), lower snapshot rate for far players, and compression.
- **"Delta against what?"** Against the client's acknowledged state, never "the last one I
  sent", because sends can be lost or dropped. Explain what happens on loss (nothing: the
  baseline is just older).
- **"Why quantize in the simulation instead of only on the wire?"** If only the wire were
  rounded, the server would simulate with exact positions while the client reconciled against
  rounded ones, and prediction would mispredict by up to 1/64 unit every tick.
- **"How do you scale a game server across cores?"** Shard by room, pin each room to one
  thread, keep rooms independent. Contrast with locking a shared World (contention,
  non-determinism) and with one thread per room (overhead).
- **"What limits one room?"** Snapshot fan-out is O(players²) bytes: each of N players gets a
  delta that mentions up to N players. See the numbers above: per-player bandwidth grows
  linearly with the room size, total bandwidth quadratically.
- **"How do you know?"** A load test with real protocol bots, server-reported tick times and
  CPU, and reproducible scenarios in a script.

## Tests

- `InputCodecTest`: round trip, size, and 18 hostile messages (truncated, oversized, bad
  counts, seq 0 or decreasing, unknown key bits, NaN or out-of-range aim, bad view flag,
  negative or infinite view, trailing bytes).
- `SnapshotCodecTest`: full round trip, a delta sends only what changed (exact byte count),
  joins/leaves/score changes survive deltas, an unknown baseline is refused, shot fields
  round-trip (rewound hitbox at full precision).
- `ProtocolVectorsTest` (Java) and `codec.test.ts` (TypeScript): the same bytes, decoded and
  encoded identically by both languages, including a delta against an older baseline.
- `GameLoopTest.clientsThatAckGetDeltasOthersGetFullSnapshots`: an acking client gets a delta
  less than half the size, a client claiming a future tick gets a full snapshot, both decode
  to the same world.
- `RoomManagerTest`: lowest room first, requested rooms, bounds, and a 64-thread race that
  never over-fills a room.
- `ServerEndToEndTest`: a real WebSocket client that acks (so it runs on deltas), overflow into
  room 2, a full room refused until someone leaves.

## Things to try

1. `?room=2` in two browser windows, `?room=3` in a third: separate worlds.
2. Debug panel: "Snapshot size" and "Bandwidth in / out", with the bots walking. Then the
   **Bad Wi-Fi** preset: deltas stay decodable, "Undecodable deltas" stays 0.
3. `.\loadtest\run-scenarios.ps1` with the server running with `LAGLESS_ROOM_CAPACITY=256`.

## Known simplifications

- **TCP, not UDP.** WebSockets run over TCP, so a lost packet delays everything behind it
  (head-of-line blocking). Delta-against-ack is what you'd do on UDP too, so the design
  carries over to WebTransport or a native client.
- **No interest management.** Everyone in a room hears about everyone. It's the next lever for
  big rooms.
- **Bodies are encoded per distinct baseline.** With very spread-out pings there are more
  distinct baselines per tick; a full implementation would cap that (e.g. round baselines down
  to a few recent ticks).
- **Rooms are never closed.** An empty room costs microseconds per tick; with at most 64 rooms
  that's fine.
