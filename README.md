# LagLess

A real-time multiplayer browser arena (top-down 2D, move + shoot) built to show **netcode**: an
authoritative Java/Netty server, client-side prediction, server reconciliation, entity
interpolation and lag compensation, plus load testing with measured numbers.

> Status: **Stage 5 of 6** done: prediction, reconciliation, interpolation, lag compensation, and a
> binary delta protocol with rooms, load-tested.
> Walkthroughs: [Stage 1](docs/stage-1.md) · [Stage 2](docs/stage-2.md) · [Stage 3](docs/stage-3.md) · [Stage 4](docs/stage-4.md) · [Stage 5](docs/stage-5.md).

- At 150 ms simulated RTT, keypress-to-movement goes from **~207 ms** (naive) to **0–32 ms**
  (predicted), with client and server movement proven bit-identical by shared test vectors.
- Other players are interpolated: frozen frames drop from **51–71%** (raw snapshots) to **0%**
  under simulated jitter and loss, helped by a server-side input jitter buffer.
- Shots are lag-compensated: at 150 ms RTT, aiming at what you see hits **31 of 32** times
  (vs **18 of 55** without rewinding), and the server's rewound hitbox matches the shooter's
  screen **exactly** (0.000 units of error).
- Input redundancy (each message repeats the last 3 commands): at 5% packet loss, prediction
  corrections drop from **38 to 0** and no shots are lost.
- Binary delta snapshots (Quake 3 style, against the client's acked tick): a 32-player room
  costs each player **5.5 KB/s** instead of **96 KB/s** with JSON (17× less), and stays fully
  decodable at 10% packet loss.
- Rooms pinned to a pool of game threads: **512 players in 16 rooms** at 29.5 ticks/s, 0.5 ms
  per room tick, **6.3%** server CPU; one room holds **256 players** at 28.6+ ticks/s (where
  bandwidth, 31 KB/s per player, is the limit). [Load test details](docs/stage-5.md#the-load-test).

### Load test (Ryzen 7 8845HS laptop, bots on the same machine, everyone shooting)

| Scenario | Per player down / up | Room tick avg | Tick rate | Server CPU |
|---|---|---|---|---|
| 1 room × 32 | 4.4 / 0.85 KB/s | 1.35 ms | 29.7/s | 1.8% |
| 1 room × 256 | 30.8 / 0.85 KB/s | 5.60 ms | 28.6/s | 4.3% |
| 16 rooms × 32 | 4.4 / 0.85 KB/s | 0.52 ms | 29.5/s | 6.3% |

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

Load test (headless Java bots that speak the real protocol; the server must allow big rooms):

```powershell
$env:LAGLESS_ROOM_CAPACITY=256; .\gradlew.bat :server:run
```

```powershell
.\gradlew.bat :loadtest:run --args="--bots 128 --rooms 4 --shoot"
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
| `server/` | Netty WebSocket server, rooms on a pool of fixed-timestep game threads, binary delta protocol, validation, rate limits |
| `loadtest/` | Headless Java bots and load-test scenarios (`run-scenarios.ps1`, results in `results.csv`) |
| `client/` | TypeScript + Canvas client (Vite), network condition simulator, debug overlay |
| `shared/` | Cross-language test vectors (Java and TypeScript must both match them bit-for-bit) |
| `docs/` | [Wire protocol](docs/protocol.md) and per-stage walkthroughs |

## Roadmap

1. ✅ Authoritative server, naive client, network simulator
2. ✅ Client-side prediction + server reconciliation
3. ✅ Entity interpolation
4. ✅ Shooting + lag compensation
5. ✅ Binary protocol, delta snapshots, rooms, load testing
6. CI, deployment, benchmarks, demo
