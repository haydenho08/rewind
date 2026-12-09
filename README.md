# LagLess

A real-time multiplayer browser arena (top-down 2D, move + shoot) built to show **netcode**: an
authoritative Java/Netty server, client-side prediction, server reconciliation, entity
interpolation and lag compensation, plus load testing with measured numbers.

> Status: **Stage 1 of 6 (naive foundation)** done. See [docs/stage-1.md](docs/stage-1.md).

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

## Layout

| Folder | What |
|---|---|
| `sim/` | Pure, deterministic game simulation (Java, no dependencies) |
| `server/` | Netty WebSocket server, fixed-timestep game loop, validation, rate limits |
| `client/` | TypeScript + Canvas client (Vite), network condition simulator, debug overlay |
| `docs/` | [Wire protocol](docs/protocol.md) and per-stage walkthroughs |

## Roadmap

1. ✅ Authoritative server, naive client, network simulator
2. Client-side prediction + server reconciliation
3. Entity interpolation
4. Shooting + lag compensation
5. Binary protocol, delta snapshots, rooms, load testing
6. CI, deployment, benchmarks, demo
