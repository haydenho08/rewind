# Stage 6: polish, CI and deployment

> Goal: anyone (a recruiter, an interviewer, future you) can see it work in 10 seconds, trust
> that it's tested, and run it with one command.

## What we built

| Piece | Where | Why |
|---|---|---|
| Static hosting of the client | `server/.../net/StaticFiles.java`, `HttpFallbackHandler` | One process serves the page **and** the game: one deploy, one URL, a same-origin WebSocket. |
| Dockerfile | `Dockerfile`, `.dockerignore` | Multi-stage build: Node builds the client, a JDK builds the server, the final image is a JRE plus the built files, running as a non-root user. |
| CI | `.github/workflows/ci.yml` | Every push: Java build + tests, client typecheck + tests + build, and the Docker image build. |
| Comparison GIF | `docs/media/netcode-150ms.gif`, `tools/gif/` | Naive vs prediction vs interpolation at 150 ms, recorded from the real client. |
| README | `README.md` | Results first, then architecture (Mermaid), then how to run it. |

## One process serves everything

The client already connected to `<same host>/ws` (Vite proxies it in development), so in
production the Java server can serve the built client itself. That saves a second service, a
CDN setup and any cross-origin configuration.

`StaticFiles` reads `client/dist` **into memory once at startup** and serves by exact path
lookup. This shuts out a classic static-server bug, path traversal (`/../../etc/passwd`,
`/%2e%2e/`), by construction: a request can only ever name one of the preloaded keys, and
nothing is ever resolved against the filesystem. It also means serving never touches the disk,
so it can't block a Netty I/O thread. The whole client is ~30 KB, so memory isn't a concern.

Caching: Vite puts a content hash in every file under `assets/`, so those are cached for a
year (`immutable`); `index.html` is `no-cache`, so a new deploy is picked up immediately. Only
`GET` and `HEAD` are allowed (anything else gets a `405`), and responses carry
`X-Content-Type-Options: nosniff`.

Tests: `StaticFilesTest` (exact paths, cache headers, ten traversal attempts that find
nothing, a directory without `index.html` refused) and an end-to-end test over real HTTP.

## The Docker image

Three stages, so the final image has no compiler, no Node and no source code:

1. `node:24-alpine` runs `npm ci` and `npm run build` (the typecheck needs `shared/` for the
   test vectors, so it's copied in).
2. `eclipse-temurin:21-jdk` runs `./gradlew :server:installDist` (tests run in CI, not in the
   image build).
3. `eclipse-temurin:21-jre-alpine` with the server's jars and the client's `dist/`, as a
   non-root user. `-XX:MaxRAMPercentage=75` sizes the heap from the container's memory limit,
   since cheap hosts give 256–512 MB.

The server reads `PORT` (hosts set it), `REWIND_STATIC_DIR` (set in the image),
`REWIND_GAME_THREADS` and `REWIND_ROOM_CAPACITY`. On a 1-CPU host it runs one game thread,
which handles several rooms of 32 (each costs about 1 ms of a 33 ms tick).

One fix along the way: `gradlew` was stored in git without its executable bit (the repo was
created on Windows), so it would have failed on Linux CI with "permission denied". It's now
`100755`.

**Not verified locally:** Docker Desktop wasn't running on this machine, so the image build is
checked by the CI `docker` job instead.

## CI

Three parallel jobs on `ubuntu-latest`:

- **Java**: `./gradlew build` (sim, server, loadtest; 109 tests including the shared
  movement and protocol vectors), with test reports uploaded if anything fails.
- **Client**: `npm ci`, typecheck, Vitest (prediction, reconciliation, interpolation, hitscan,
  movement and protocol vectors), production build.
- **Docker**: the image builds.

The cross-language test vectors are the important part: if someone changes the movement code
or the wire format in only one language, **both** CI jobs can catch it. That's the regression
test for "client and server agree".

## The comparison GIF

`tools/gif/` records it from the real client, not a mock-up:

- **The same scripted input three times.** Right, down, left, stop, up, right, with sharp
  turns and a stop, because that's where the techniques differ. Each run first walks the player
  to the same start point (not recorded), then switches the netcode settings live.
- **A label bar that shows the keys held at that instant**, so input lag is visible as the
  gap between the arrow changing and the circle moving.
- **Headless Chrome, driven over the DevTools Protocol** (with Node's built-in WebSocket, no
  extra dependencies). The first attempt used the in-app browser while it wasn't on screen, and
  the browser throttled the page's timers to about once a second. That would have broken the
  game's own 30 Hz input loop too, so those frames would have been wrong, not just few. Headless
  pages are never throttled.
- Frames are posted to a tiny local receiver and stitched with Pillow, using one shared
  64-colour palette (319 KB for 6 s at 20 fps).

## Deployment: Render

The live demo runs on Render's free plan, configured by `render.yaml` (a Render Blueprint),
so the deployment is in version control like everything else:

- **Docker runtime**: Render builds the same `Dockerfile` CI builds.
- **Health check** at `/health`: Render only switches traffic to a new deploy once it answers,
  so a broken build never replaces a working one.
- **Region Ohio**: the closest to Toronto. For a game, the server's location *is* latency.
- **One game thread** (`REWIND_GAME_THREADS=1`): the free instance has a fraction of a CPU.
- **Auto-deploy on push to `main`**, after CI's checks on the same commit.

Render terminates TLS, so the page is `https://` and the client automatically connects with
`wss://` (it picks the scheme from the page). The trade-off of the free plan: the service
sleeps after ~15 minutes without traffic, and the first visitor after that waits about a
minute while it starts. Fine for a portfolio link; a paid instance (or Fly.io) avoids it.

Other hosts that would run the same image: Fly.io (machines close to players, card
required), Koyeb (free instance).

## From demo to game

Two changes so a visitor gets a game, not a lab:

**The netcode lab is behind `?debug`.** Normal visitors see the arena, the scoreboard, a
3-line status (connection, ping, room) and an About panel linking to the lab. Without
`?debug` the client uses the default settings and **ignores stored ones**: someone who
switched prediction off in the lab shouldn't later come back to a game that feels broken.

**The client reconnects by itself.** A dropped socket used to mean "Reload to reconnect".
Now `Connection` reopens it:

- **Exponential backoff with jitter** (1, 2, 4, ... 10 s, ±25%). When a server restarts,
  every client reconnects at once; spreading them out avoids a thundering herd. The backoff
  only resets once the server *welcomes* us, so a "room full" refusal doesn't loop every second.
- **Socket generations.** The network simulator may still hold delayed messages from the dead
  socket. Each socket gets a generation number, and anything from an older one is dropped,
  so an old snapshot can never be applied to the new session. (Checked by reconnecting at
  150 ms simulated lag: 0 prediction corrections, 0 undecodable snapshots afterwards.)
- **A fresh session.** The new server session gives a new player id, input seqs restart
  from 1, and there are no shared snapshot baselines, so the client resets its predictor,
  interpolation buffers and snapshot decoder.

**The server says goodbye, when it gets the chance.** On shutdown the server stops accepting,
then sends every player a WebSocket close frame with code **1012, "Service Restart"**, before
closing, so the client can show "Server is restarting for an update" instead of a bare
disconnect. Tested in `ServerEndToEndTest.shutdownTellsPlayersTheServerIsRestarting`.

**What actually happens on Render (measured).** During a live deploy, with a recorder on the
browser's WebSocket, the old connection died with close code **1006** (abnormal: no close frame
at all) one second after Render marked the new instance live (02:43:20 live, 02:43:21 drop).
Render's proxy cuts existing WebSocket connections when it switches traffic, before our
server's goodbye can reach anyone. So on Render players see "Connection lost", and the client
is back in the game about **2 s** later (02:43:21 drop, 02:43:23 playing again), on the new
version, without a reload. The 1012 path still matters on hosts that let the server close its
own connections (and for a plain `docker stop`), and it costs nothing.

The lesson: the reconnect is what protects players, because it works however the connection
dies. A goodbye message is a nicety you can't rely on: the network, a proxy or a crash can
always end a connection without one.

## Interview questions this stage answers

- **"How do you deploy it?"** One Docker image; the server serves the client, so it's one
  service with a same-origin WebSocket. Explain multi-stage builds and why the final image is
  JRE-only and non-root.
- **"How do you know client and server stay in sync as the code changes?"** Shared test
  vectors that both languages must match bit-for-bit, run in CI on every push.
- **"How did you prevent path traversal in your static server?"** Don't resolve paths at all:
  preload a fixed set of files and look them up by exact key.
- **"What happens to players when you deploy?"** Their connection drops (on Render the proxy
  cuts it with no close frame; elsewhere the server sends close code 1012), the clients back
  off with jitter, reconnect to the new instance about 2 s later and reset their per-session
  state. Explain why the backoff has jitter, why messages from the old socket are dropped, and
  why you can't rely on a goodbye message.
- **"What would you do with more time?"** Interest management (send each player only nearby
  players), UDP via WebTransport (no head-of-line blocking), profiling the ~90 ms tick spikes
  at 128+ players in one room, and regional servers.

## Known simplifications

- No HTTPS in the server itself: hosts terminate TLS in front of it (the client picks `wss://`
  automatically on an `https://` page).
- No gzip for static files: the client is about 11 KB gzipped, and most hosts' proxies compress.
- The GIF tooling assumes Windows paths for Chrome in its README; the scripts themselves are
  portable.
