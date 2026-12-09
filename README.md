# LagLess

A real-time multiplayer browser arena (top-down 2D, move + shoot) built to show **netcode**: an
authoritative Java/Netty server, client-side prediction, server reconciliation, entity
interpolation and lag compensation, plus load testing with measured numbers.

> Status: **Stage 2 of 6** done: client-side prediction + server reconciliation.
> Walkthroughs: [Stage 1](docs/stage-1.md) · [Stage 2](docs/stage-2.md).

At 150 ms simulated RTT, keypress-to-movement goes from **~207 ms** (naive) to **0–32 ms**
(predicted), with client and server movement proven bit-identical by shared test vectors.

## Run it locally (Windows / PowerShell)

Requirements: JDK 21, Node 20+.

```powershell
.\gradlew.bat :server:run
```

Then, in a second terminal:

```powershell
cd client; npm install; npm run dev
```

Open http://localhost:5173 (open two windows to see multiplayer). Use the **Network
simulator** panel to add latency, jitter and packet loss.

Run the tests:

```powershell
.\gradlew.bat build
```

```powershell
cd client; npm test
```

## Layout

| Folder | What |
|---|---|
| `sim/` | Pure, deterministic game simulation (Java, no dependencies) |
| `server/` | Netty WebSocket server, fixed-timestep game loop, validation, rate limits |
| `client/` | TypeScript + Canvas client (Vite), network condition simulator, debug overlay |
| `shared/` | Cross-language test vectors (Java and TypeScript must both match them bit-for-bit) |
| `docs/` | [Wire protocol](docs/protocol.md) and per-stage walkthroughs |

## Roadmap

1. ✅ Authoritative server, naive client, network simulator
2. ✅ Client-side prediction + server reconciliation
3. Entity interpolation
4. Shooting + lag compensation
5. Binary protocol, delta snapshots, rooms, load testing
6. CI, deployment, benchmarks, demo
