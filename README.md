# Rewind

[![CI](https://github.com/haydenho08/rewind/actions/workflows/ci.yml/badge.svg)](https://github.com/haydenho08/rewind/actions/workflows/ci.yml)

A real-time multiplayer browser arena (top-down 2D, move and shoot) built to show **netcode**:
an authoritative Java/Netty server, client-side prediction, server reconciliation, entity
interpolation and lag compensation, over a binary delta-compressed protocol, load-tested
with measured numbers. The game stays simple on purpose; the networking is the project.

The name comes from lag compensation: when you fire, the server **rewinds** the other
players to where they were on your screen, then checks the hit.

**Live demo:** [lagless.onrender.com](https://lagless.onrender.com) (free tier: the first visit after a quiet spell takes about a minute to wake the server) · **Stack:** Java 21, Netty, TypeScript, HTML Canvas, Vite,
JUnit 5, Vitest, GitHub Actions, Docker

![The same 6 seconds of input at 150 ms round-trip time: naive, with prediction, and with interpolation](docs/media/netcode-150ms.gif)

*The same scripted 6 s of input, recorded from the real client at 150 ms round-trip time.
**Left:** naive, the player moves only when the server says so (~200 ms after the key).
**Middle:** client-side prediction, the player moves instantly; the other player still jumps
between 30 Hz snapshots. **Right:** plus entity interpolation, everyone moves smoothly. The
yellow label shows the keys held at that instant.*

## Results

| Technique | Problem it solves | Measured |
|---|---|---|
| Client-side prediction + server reconciliation | Input lag: you wait a round trip to see your own move | Keypress to movement **~207 ms → 0–32 ms** at 150 ms RTT; client and server movement **bit-identical** (shared test vectors) |
| Entity interpolation (+ server input jitter buffer) | Other players stutter at 30 snapshots/s with jitter | Frozen frames **51–71% → 0%** under jitter and loss |
| Lag compensation (server rewind, Valve style) | You aim at where people *were* on your screen | Hits on what you see: **31 of 32** (vs **18 of 55** without); rewound hitbox matches the shooter's screen **exactly** (0.000 units) |
| Input redundancy (each message repeats the last 3 commands) | Lost packets drop inputs and shots | At 5% loss, prediction corrections **38 → 0**, no shots lost |
| Binary protocol + delta snapshots (Quake 3 style) | JSON snapshots cost too much bandwidth | 32-player room: **96 KB/s → 5.5 KB/s** per player (17× less); decodable at **10% loss** |
| Rooms pinned to a pool of game threads | One game loop can't use many cores | **512 players in 16 rooms** at 29.5 ticks/s, 0.5 ms per room tick, **6.3%** CPU |

### Load test

Headless Java bots that speak the real protocol (binary inputs, acks, redundancy) and
shoot each other. Ryzen 7 8845HS laptop, bots on the same machine (so these are lower bounds).

| Scenario | Per player down / up | Room tick avg | Tick rate | Server CPU |
|---|---|---|---|---|
| 1 room × 32 | 4.4 / 0.85 KB/s | 1.35 ms | 29.7/s | 1.8% |
| 1 room × 256 | 30.8 / 0.85 KB/s | 5.60 ms | 28.6/s | 4.3% |
| 16 rooms × 32 | 4.4 / 0.85 KB/s | 0.52 ms | 29.5/s | 6.3% |

A single room is limited by **bandwidth**, which grows with the square of the room size
(256 players ≈ 65 Mbit/s for the room), not by CPU. Rooms scale flat because they share
nothing. Full numbers and method: [Stage 5 walkthrough](docs/stage-5.md#the-load-test),
raw data: [`loadtest/results.csv`](loadtest/results.csv).

## Architecture

```mermaid
flowchart LR
    subgraph Browser["Browser client (TypeScript)"]
        IN["Input sampler<br/>30 Hz usercmds"] --> PRED["Prediction +<br/>reconciliation"]
        PRED --> RENDER["Canvas renderer"]
        INTERP["Entity interpolation<br/>~100 ms in the past"] --> RENDER
        CODEC["Binary codec<br/>delta decoder"] --> PRED
        CODEC --> INTERP
        NETSIM["Network simulator<br/>latency, jitter, loss"]
    end

    subgraph Server["Java server (one process)"]
        subgraph Netty["Netty event loops (I/O threads)"]
            DEC["Decode + validate<br/>rate limits"]
            WRITE["writeAndFlush"]
        end
        Q[["Concurrent queue<br/>per room"]]
        subgraph Game["Game threads (GameLoopGroup)"]
            ROOM["Room: World tick<br/>jitter buffer, hitscan"]
            HIST["Snapshot history<br/>64 ticks"]
            LAGC["Lag compensation<br/>rewind targets"]
            DELTA["Delta encoder<br/>per acked baseline"]
        end
    end

    SIM["sim/: pure deterministic<br/>simulation (Java + TS twin)"]

    IN -- "binary input: cmds + ack" --> NETSIM
    NETSIM -- "WebSocket" --> DEC
    DEC --> Q --> ROOM
    ROOM --> HIST
    HIST --> LAGC --> ROOM
    HIST --> DELTA --> WRITE
    WRITE -- "binary delta snapshot" --> NETSIM
    NETSIM --> CODEC
    SIM -.-> ROOM
    SIM -.-> PRED
```

Key rules the code follows:

- **The server is authoritative.** Clients send only inputs (keys, aim, sequence number),
  never positions. Every message is validated and rate-limited ("never trust the client").
- **One thread owns each room.** Netty threads parse and validate; they hand events to a room
  through a lock-free queue. The room's game thread is the only one that touches its World, so
  the simulation needs no locks. Ticks never block on I/O.
- **One simulation, two languages.** `sim/` (Java) and `client/src/sim/` (TypeScript) are a
  line-by-line translation, checked bit-for-bit against shared test vectors, so prediction
  agrees with the server exactly. The binary codec is checked the same way.

One round trip, from a keypress to a corrected prediction:

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server (room thread)
    C->>C: sample keys as cmd 42, apply it locally (prediction)
    C->>S: input [cmds 39-42] + ack tick 1001
    S->>S: queue in jitter buffer, apply one cmd per tick
    S->>S: tick 1003: step World, resolve shots against rewound targets
    S->>C: snapshot 1003, delta vs 1001, last applied cmd = 42
    C->>C: decode delta, take server state, replay unacked cmds (reconciliation)
    C->>C: draw others between snapshots ~100 ms ago (interpolation)
```

## Run it

Requirements: JDK 21, Node 24.

```powershell
.\gradlew.bat :server:run
```

```powershell
cd client; npm install; npm run dev
```

Open http://localhost:5173 to play. Open http://localhost:5173/?debug for the **netcode lab**: a
live stats overlay, a **Network simulator** panel to add latency, jitter and packet loss, and a
**Netcode** panel to switch each technique on and off. (The live demo has the same `?debug`
view.) `?room=3` in the URL joins a specific room. For opponents, run bots (add `--shoot` to have them fire back):

```powershell
cd client; npm run bot -- 2
```

**One container** (the server also serves the built client):

```powershell
docker build -t rewind .
```

```powershell
docker run -p 8080:8080 rewind
```

**Tests** (also run by CI on every push):

```powershell
.\gradlew.bat build
```

```powershell
cd client; npm test
```

**Load test** (the server must allow big rooms):

```powershell
$env:REWIND_ROOM_CAPACITY=256; .\gradlew.bat :server:run
```

```powershell
.\gradlew.bat :loadtest:run --args="--bots 128 --rooms 4 --shoot"
```

## How it was built

In six stages, each with a teaching walkthrough (what was built, why, the trade-offs, and the
interview questions it answers):

1. [Authoritative server, naive client, network simulator](docs/stage-1.md)
2. [Client-side prediction + server reconciliation](docs/stage-2.md)
3. [Entity interpolation](docs/stage-3.md)
4. [Shooting + lag compensation](docs/stage-4.md) (and the "shot around the corner" trade-off)
5. [Binary protocol, delta snapshots, rooms, load testing](docs/stage-5.md)
6. [CI, Docker, deployment, this README](docs/stage-6.md)

Wire format: [docs/protocol.md](docs/protocol.md).

## Layout

| Folder | What |
|---|---|
| `sim/` | Pure, deterministic game simulation (Java, no dependencies) |
| `server/` | Netty WebSocket server, rooms on a pool of fixed-timestep game threads, binary delta protocol, validation, rate limits, static hosting of the client |
| `client/` | TypeScript + Canvas client (Vite), network condition simulator, debug overlay |
| `loadtest/` | Headless Java bots and load-test scenarios |
| `shared/` | Cross-language test vectors (Java and TypeScript must both match them bit-for-bit) |
| `tools/gif/` | Records the comparison GIF from the real client (headless Chrome) |
| `docs/` | Wire protocol and per-stage walkthroughs |

## References

- Gabriel Gambetta, *Fast-Paced Multiplayer* (parts I–IV)
- Valve, *Source Multiplayer Networking*; Yahn Bernier, *Latency Compensating Methods in
  Client/Server In-game Protocol Design and Optimization*
- Glenn Fiedler, *Fix Your Timestep!* and *Snapshot Compression*
- The Quake 3 network model (delta snapshots against acknowledged state)
