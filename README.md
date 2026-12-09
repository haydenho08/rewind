# LagLess

A real-time multiplayer browser arena (top-down 2D, move + shoot) built to show **netcode**: an
authoritative Java/Netty server, client-side prediction, server reconciliation, entity
interpolation and lag compensation, plus load testing with measured numbers.

> Status: **Stage 4 of 6** done: prediction, reconciliation, entity interpolation, and shooting with lag compensation.
> Walkthroughs: [Stage 1](docs/stage-1.md) · [Stage 2](docs/stage-2.md) · [Stage 3](docs/stage-3.md) · [Stage 4](docs/stage-4.md).

- At 150 ms simulated RTT, keypress-to-movement goes from **~207 ms** (naive) to **0–32 ms**
  (predicted), with client and server movement proven bit-identical by shared test vectors.
- Other players are interpolated: frozen frames drop from **51–71%** (raw snapshots) to **0%**
  under simulated jitter and loss, helped by a server-side input jitter buffer.
- Shots are lag-compensated: at 150 ms RTT, aiming at what you see hits **31 of 32** times
  (vs **18 of 55** without rewinding), and the server's rewound hitbox matches the shooter's
  screen **exactly** (0.000 units of error).
- Input redundancy (each message repeats the last 3 commands): at 5% packet loss, prediction
  corrections drop from **38 to 0** and no shots are lost.

## Run it locally (Windows / PowerShell)

Requirements: JDK 21, Node 20+.

```powershell
.\gradlew.bat :server:run
```

Then, in a second terminal:

```powershell
cd client; npm install; npm run dev
```

Open http://localhost:5173. Use the **Network simulator** panel to add latency, jitter and
packet loss, and the **Netcode** panel to switch each technique on and off. For other players
to watch, run walking bots (or open a second window). Aim with the mouse and hold the left
button to fire; add `--shoot` for bots that shoot back:

```powershell
cd client; npm run bot -- 2
```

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
3. ✅ Entity interpolation
4. ✅ Shooting + lag compensation
5. Binary protocol, delta snapshots, rooms, load testing
6. CI, deployment, benchmarks, demo
