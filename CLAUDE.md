# Rewind — project memory

Rewind is a real-time multiplayer browser game (top-down 2D arena: move + shoot) built by
Hayden Ho (first-year Software Engineering, York University) as a resume project for
Summer 2027 SWE internships. **The game stays simple; the point is the netcode**: an
authoritative Java server with client-side prediction, server reconciliation, entity
interpolation, lag compensation, and load testing with measured numbers.

## How we work (read this first)

- We build in **stages**. After each stage, STOP and walk Hayden through what was built and
  why, like a professor: name the concepts and the interview questions they answer.
  **Do not start the next stage until Hayden says so.**
- Hayden must be able to explain every design choice in an interview. Prefer clear,
  well-commented code over clever code. Explain trade-offs, not just choices.
- Use the terminology of Gabriel Gambetta's "Fast-Paced Multiplayer" series and Valve's
  "Source Multiplayer Networking" article (tick, snapshot, usercmd/input, client-side
  prediction, server reconciliation, entity interpolation, lag compensation, etc.).
- Each stage gets a short teaching walkthrough in `docs/stage-N.md`.
- Actually run things: build with Gradle, run tests until they pass, start the server and
  client and check them end to end before calling a stage done.

## Git rules

- Commit as **Hayden Ho <hydnho@gmail.com>** (set with `git config` in this repo) so
  commits count on Hayden's GitHub contribution graph. GitHub username: `haydenho08`.
- **Never add `Co-Authored-By` or any Claude/AI attribution lines** to commit messages.
- Make small, meaningful commits (one idea per commit, imperative subject line).
- **Ask Hayden before creating a remote repo or pushing to one.**

## Tech stack

- Server: Java 21, Netty (WebSocket), Gradle (wrapper checked in), JUnit 5
- Client: TypeScript + HTML Canvas (Vite), no game engine
- Protocol: documented in `docs/protocol.md`. JSON until Stage 5, then binary.

## Stages

1. **Foundation (deliberately naive)** — fixed-timestep server loop (30 ticks/s) owns all
   state; clients send only inputs (keys + sequence number) and draw whatever the server
   sends. Join/move/leave. Network condition simulator (latency, jitter, loss) with a debug
   panel; debug overlay with ping, tick rate, messages/sec.
2. **Client-side prediction + server reconciliation** — own player moves instantly; on each
   authoritative state, replay unacknowledged inputs. Shared deterministic movement
   simulation (client and server agree). Tests for reconciliation.
3. **Entity interpolation** — other players render slightly in the past, interpolated
   between snapshots. Handle late and missing snapshots.
4. **Gameplay + lag compensation** — shooting, health, respawn, scoreboard. Server rewinds
   other players to what the shooter saw (short history buffer). Explain the fairness
   trade-off ("shot around the corner").
5. **Performance + scale** — binary protocol, delta snapshots, multiple rooms. Headless Java
   bot client + load test: max players per room/server, CPU time per tick, bandwidth per
   player. Numbers go in the README.
6. **Polish** — GitHub Actions CI, deploy (cheap WebSocket-friendly hosting), resume-ready
   README with Mermaid architecture diagram, side-by-side GIFs (naive vs predicted vs
   interpolated at 150 ms), benchmarks, live demo link.

## Engineering standards

- The game simulation (`sim/`) is **pure and deterministic**, has no networking or
  threading code, and is unit-tested.
- Server ticks **never block on I/O**. Netty event loops do all socket I/O and parsing; the
  single game-loop thread owns all game state. Data crosses between them only through a
  concurrent queue (inbound) and Netty's thread-safe `writeAndFlush` (outbound).
- **Never trust the client**: validate every client message on the server, and rate-limit
  inputs.

## Layout

```
sim/      pure deterministic game simulation (no deps)            — Java
server/   Netty WebSocket server, game loops, rooms, protocol     — Java
loadtest/ headless Java bots + load test runner (links server codecs) — Java
client/   Vite + TypeScript canvas client, network simulator      — TS
docs/     protocol.md, stage-N.md teaching walkthroughs
```

## Commands (PowerShell, from repo root)

```powershell
.\gradlew.bat build              # compile + run all Java tests
.\gradlew.bat :server:run        # start server on :8080 (PORT env var overrides)
cd client; npm install; npm run dev   # client on http://localhost:5173 (proxies /ws)
docker build -t rewind .             # one image: server + built client (REWIND_STATIC_DIR)
cd client; npm test                   # Vitest: prediction/reconciliation + movement/protocol vectors
.\gradlew.bat :server:installDist :loadtest:installDist   # runnable jars for load testing
.\loadtest\run-scenarios.ps1         # load test scenarios -> loadtest\results.csv (server must run)
```

- Server env vars: `PORT`, `REWIND_GAME_THREADS` (default cores/2), `REWIND_ROOM_CAPACITY`
  (default 32; load tests use 256). For load tests run the server as a plain JVM:
  `$env:REWIND_ROOM_CAPACITY=256; java -cp "server/build/install/server/lib/*" dev.rewind.server.Main`.
- The binary protocol also exists twice (`server/.../protocol/*Codec.java`, `client/src/net/codec.ts`),
  checked against `shared/test-vectors/protocol.json` (regenerate the same way as movement).
- Movement exists twice: `sim/.../Movement.java` and `client/src/sim/movement.ts`. Keep them a
  line-by-line translation (same operations, same order). Both are checked bit-for-bit against
  `shared/test-vectors/movement.json`; after an intentional movement change, regenerate with
  `$env:REWIND_REGENERATE_VECTORS=1; .\gradlew.bat :sim:test` and commit the new file.

## Status

- Stage 1: done. Stage 2: done on branch `stage-2-prediction`. Stage 3: done on branch
  `stage-3-interpolation` (from stage 2). Stage 4: done on branch `stage-4-lag-compensation`
  (from stage 3). Stage 5: done on branch `stage-5-performance` (from stage 4). Stage 6: done. All stages are on `main`, pushed to
  https://github.com/haydenho08/rewind (public; CI green). Live demo on Render's free plan at
  https://lagless.onrender.com, deployed from `render.yaml` on every push to `main`.
- Input redundancy is in (end of Stage 4): each input message carries the last 3 commands
  again; `Session.takeNewCommands` drops repeats and rate-limits NEW commands only (per-message
  limiting would be a 4x speed hack).
- Bots: `cd client; npm run bot -- N` (add `--shoot` for bots that fire back; `scripts/bot.ts`, run by
  Node's built-in TypeScript support, sharing `codec.ts`). Stopping a bot task can leave the `node scripts/bot.ts`
  process running (same as the Gradle server); check for stale bots by PID before measuring,
  and pick the newest player id when several bots share a name.
- Normal visitors get the game only; `?debug` shows the netcode lab (overlay, toggles, netsim) and
  is the only mode that reads/writes stored settings. Use `?debug` when measuring.
- Client dev hook: in dev builds `window.rewind` is the client instance (handy for measuring).
  When the session isn't on screen the browser pane is a background page: rAF stalls but timers
  run, so drive `rewind.drawFrame(performance.now())` from a 60 Hz setInterval to measure.
- Stopping the dev server: `gradlew :server:run` forks a JVM from the Gradle daemon, so stop it by
  the PID listening on :8080 (main class `dev.rewind.server.Main`), never by killing all java.exe.
