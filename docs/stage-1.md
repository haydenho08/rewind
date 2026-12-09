# Stage 1: the deliberately naive foundation

> Goal: an authoritative server that owns the world, and a "dumb terminal" client.
> It works, and at 150 ms it feels awful. Stages 2–4 fix that feeling one technique at a time.

## What we built

```
 Browser (TypeScript)                          Java server
┌──────────────────────────┐   WebSocket   ┌──────────────────────────────────────────┐
│ KeyboardInput  (bitmask) │               │ Netty event loops (I/O threads)           │
│ every 1/30 s: send       │──input───────▶│  GameSocketHandler: parse → validate →    │
│   {seq, keys}            │               │  rate-limit → queue.add(event)            │
│                          │               │              │ ConcurrentLinkedQueue      │
│ NetworkSimulator         │               │              ▼                            │
│  (delay / jitter / loss) │               │ Game-loop thread (30 Hz, fixed timestep)  │
│                          │◀──snapshot────│  drain queue → World.applyInput → tick    │
│ Renderer: draw last      │               │  → encode snapshot once → send to all     │
│   snapshot, as-is        │               │                                          │
└──────────────────────────┘               │ sim/ (pure): World, Movement, InputCmd   │
                                           └──────────────────────────────────────────┘
```

| Piece | Where | Why it exists |
|---|---|---|
| `Movement.step` | `sim/` | Movement as a pure function. Stage 2's prediction runs this same rule on the client. |
| `World` | `sim/` | All game state plus the rules that change it. No threads, no clocks, no I/O. |
| `InputCmd(seq, keys)` | `sim/` | Valve's *usercmd*. Each one is worth exactly one tick (1/30 s) of movement. |
| `GameLoop` | `server/game` | Fixed-timestep loop on its own thread. Owns the `World`. |
| `GameSocketHandler` | `server/net` | Runs on Netty threads. Validates and forwards events to the loop; never touches state. |
| `ClientMessageParser` | `server/protocol` | The "never trust the client" gate. |
| `TokenBucket` | `server/net` | Per-connection rate limiting. |
| `NetworkSimulator` | `client/src/net` | Fake latency, jitter and loss, so you can feel bad networks on localhost. |

## Concepts, and the interview questions they answer

### 1. Authoritative server: "Why not let clients send their positions?"
If a client says "I'm at (500, 300)", a cheater can say "I'm next to the flag". In LagLess
clients send only **intent** (which keys are held). The server runs the rules and decides
where everyone is. Gambetta: *"the server is the only one with authority."* The cost is that
the client must wait a round trip to see the result of its own input. Stages 2–3 hide that
wait without giving up authority.

### 2. Fixed timestep: "How does your game loop work? What if a tick runs late?"
The loop advances the world in steps of exactly 1/30 s (Valve: the *tickrate*). It
schedules ticks against an absolute deadline (`nextTick += TICK_NANOS`), not "sleep 33 ms
after each tick". That way small delays don't accumulate into drift: a late tick is followed
by an immediate catch-up tick. After a huge stall (more than 5 ticks: a GC pause, or a laptop
waking from sleep) the loop gives up catching up and resets the schedule, so the server
doesn't freeze while it burns through hundreds of ticks.

A fixed `dt` is also what makes the simulation **deterministic**. With a variable `dt`, the same
inputs give slightly different floating-point results on client and server. Stage 2 depends
on them agreeing exactly.

Windows detail: OS sleeps are coarse, often 1–15 ms. `sleepUntil` parks until about 1.5 ms
before the deadline, then spins. Measured: **30.0 ticks/s**, and once the JIT has warmed up,
a tick with one player takes about **0.04 ms** on average.

### 3. Threading model: "How do the network threads and the game thread share data safely?"
- **Netty boss group** (1 thread) accepts TCP connections.
- **Netty worker event loops** (2 × cores) each own a set of connections *for life*. One thread
  does all of a connection's reads, decoding and writes. That's why `Session`'s rate limiters
  need no locks.
- **The game-loop thread** owns the `World`. Nothing else ever reads or writes it.

Data crosses threads in exactly two places:
1. **Inbound:** handlers call `game.submit(event)`, a lock-free `ConcurrentLinkedQueue.add`.
   Events are immutable records, so they are safe to hand across threads. The game thread
   drains the queue at the start of each tick. Neither side waits for the other.
2. **Outbound:** the game thread calls `channel.writeAndFlush(frame)`. Called from outside the
   channel's event loop, Netty doesn't do the write itself. It enqueues a task on that event
   loop and returns immediately. **The tick never blocks on a socket.**

Also: if a slow client's outbound buffer passes 64 KB (the high-water mark),
`channel.isWritable()` turns false and we skip its snapshots. A newer one is 33 ms away
anyway. Without this, one bad connection could grow server memory without limit.

Pings are answered **on the event loop**, not the game thread. RTT then measures the network,
not up to 33 ms of waiting in the queue for the next tick.

### 4. Never trust the client: "How do you defend the server?"
Layered checks, cheapest first:
1. WebSocket frame payload limited to 1 KB (Netty rejects larger frames before we see them).
2. Message size limited to 512 chars, and JSON parsing limited to nesting depth 4 with short
   strings, to stop parser bombs.
3. Strict types: `seq` must be a JSON integer (`1.5`, `"1"`, `true` and `1e10` are rejected),
   `keys` may only use the 4 defined bits, and names must match an allowlist pattern. A
   rejected name like `<script>` is also why the client can draw names safely.
4. State checks: no input before `join`, only one `join`, and stale or duplicate `seq` values
   are ignored.
5. Rate limits (token bucket): inputs refill at 32/s with bursts up to 16. Since one input
   moves you one tick, **the rate limit is the speed-hack defence**: sending 1000 inputs/s gets
   you no further than sending 30/s. The 32 (not 30) absorbs clock drift between browser and
   server. The burst absorbs inputs bunched together by jitter.
6. Five protocol violations and you're disconnected; 15 s of silence and you're disconnected.

`ClientMessageParserTest` has 26 hostile-input cases.

### 5. Sequence numbers: "What happens with duplicate or out-of-order packets?"
Every input has an increasing `seq`, and the server applies only `seq > lastProcessed`. A
replayed or reordered input can't move anyone twice. A lost input is just skipped. Snapshots
carry `tick`, and the client drops any snapshot older than the one it has already drawn: 57 of
them during one 5-second "Bad Wi-Fi" test. Each player's `seq` in the snapshot is the
**acknowledgement** that Stage 2 builds reconciliation on.

### 6. The network simulator, and TCP vs UDP: "Why WebSockets? What about packet loss?"
Browsers can't send raw UDP, so WebSocket (over TCP) is the practical choice. TCP never loses
or reorders data. It turns packet loss into *latency spikes* (retransmission, plus
head-of-line blocking: everything behind a lost packet waits for it). Our simulator
deliberately models the harsher UDP-like case, with independent delays (so reordering
happens) and outright drops. That forces the code to survive both. The ideas carry over to
WebTransport or WebRTC datagrams, the real-UDP options for browsers. Latency in the simulator
is round-trip time, split half each way.

### 7. Why the naive version feels bad (measured)
The delay from keypress to the player visibly moving, measured in the browser:

| Simulated RTT | Average keypress → movement |
|---|---|
| 0 ms   | ~35 ms  |
| 150 ms | ~197 ms |

The non-network ~35–47 ms comes from waiting for the next input sample (up to 33 ms) plus
the next server tick (up to 33 ms). At 150 ms, every key you press shows up about a fifth of
a second late, and movement is only as smooth as the 30 Hz snapshot stream. With jitter it
also stutters. **That's the problem statement for Stages 2 and 3.**

Bandwidth with JSON and one player: about 2.5 KB/s downstream (30 snapshots/s, about 80
bytes each, plus pongs and stats). Snapshots grow with every player, which is the problem
statement for Stage 5.

## Things to try
1. Run the server and client, open two browser windows, and move in both.
2. Click **Typical (150 ms)** and tap a key. Watch "Inputs not yet acked" climb to about 6:
   that's how many inputs are "in flight", about 200 ms at 30 inputs/s.
3. Click **Bad Wi-Fi** and watch the stale-snapshot and dropped counters.
4. In the browser console: `lagless.conn.send({t:"input", seq:1, keys:999})`. The server
   replies with an error. Do it five times and you get disconnected.

## Known simplifications (on purpose)
- One room, up to 32 players; rooms come in Stage 5.
- Full snapshots every tick; deltas come in Stage 5.
- The snapshot rate equals the tick rate (Valve separates them: `cl_updaterate` vs tickrate).
- No origin check on the WebSocket handshake yet. That gets added before deploying in Stage 6.
