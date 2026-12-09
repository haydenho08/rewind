import "./style.css";
import { Connection } from "./net/connection";
import type { PlayerSnap, ServerMsg, StatsMsg, WelcomeMsg } from "./net/protocol";
import { KeyboardInput } from "./input";
import { Renderer } from "./render";
import { ARENA_HEIGHT, ARENA_WIDTH, PLAYER_RADIUS, PLAYER_SPEED, TICK_RATE } from "./sim/config";
import { mountNetPanel, renderOverlay } from "./ui/debug";

/**
 * Stage 1 client: deliberately NAIVE.
 *
 * It is a "dumb terminal": it samples the keyboard 30 times a second and sends each sample
 * as a numbered input command, and it draws exactly the last state the server sent, even
 * for the local player. Nothing is predicted or smoothed, so every keypress takes a full
 * round trip to show up and movement looks as choppy as the snapshot stream.
 */
class NaiveClient {
  private conn: Connection;
  private input = new KeyboardInput();
  private renderer: Renderer;

  private myId: number | null = null;
  private players: PlayerSnap[] = [];
  private lastTick = -1;
  private staleSnapshots = 0;
  private seq = 0;
  private rttMs: number | null = null;
  private serverStats: StatsMsg | null = null;
  private lastError = "";
  private status = "connecting…";
  private frames = 0;
  private fps = 0;

  constructor(private name: string) {
    this.renderer = new Renderer(document.querySelector<HTMLCanvasElement>("#game")!);
    this.conn = new Connection(Connection.defaultUrl());
    mountNetPanel(document.querySelector("#netsim")!, this.conn.sim);

    this.conn.onOpen = () => {
      this.status = "joining…";
      this.conn.send({ t: "join", name: this.name });
    };
    this.conn.onClose = (reason) => {
      this.status = `disconnected (${reason}). Reload to reconnect.`;
    };
    this.conn.onMessage = (m) => this.handle(m);

    // Input sampling at the tick rate: one command = one tick of held keys.
    setInterval(() => this.sendInput(), 1000 / TICK_RATE);
    // RTT probe. Answered by the server's network thread, so it measures the network only.
    setInterval(() => this.conn.isOpen && this.conn.send({ t: "ping", c: performance.now() }), 500);
    setInterval(() => this.updateOverlay(), 250);
    setInterval(() => {
      this.fps = this.frames;
      this.frames = 0;
    }, 1000);

    const frame = () => {
      this.frames++;
      this.renderer.draw(this.players, this.myId);
      requestAnimationFrame(frame);
    };
    requestAnimationFrame(frame);
  }

  private handle(m: ServerMsg): void {
    switch (m.t) {
      case "welcome":
        this.myId = m.id;
        this.status = "connected";
        checkConfig(m);
        break;
      case "snapshot":
        // With simulated jitter, snapshots can arrive out of order. An older snapshot than
        // the one we already drew would make players jump backwards, so we drop it.
        if (m.tick <= this.lastTick) {
          this.staleSnapshots++;
          return;
        }
        this.lastTick = m.tick;
        this.players = m.players;
        break;
      case "pong": {
        const sample = performance.now() - m.c;
        // Exponentially weighted moving average: steady number, still reacts within ~1 s.
        this.rttMs = this.rttMs === null ? sample : this.rttMs * 0.8 + sample * 0.2;
        break;
      }
      case "stats":
        this.serverStats = m;
        break;
      case "error":
        this.lastError = m.msg;
        console.warn("server error:", m.msg);
        break;
    }
  }

  private sendInput(): void {
    if (this.myId === null || !this.conn.isOpen) return;
    this.seq++;
    this.conn.send({ t: "input", seq: this.seq, keys: this.input.keys() });
  }

  private updateOverlay(): void {
    const me = this.players.find((p) => p.id === this.myId);
    const acked = me?.seq ?? 0;
    const s = this.serverStats;
    const sim = this.conn.sim;
    const rows: [string, string][] = [
      ["Status", this.status],
      ["Ping (RTT)", this.rttMs === null ? "–" : `${Math.round(this.rttMs)} ms`],
      ["Server tick rate", s ? `${s.tickRate.toFixed(1)} /s` : "–"],
      ["Server tick time", s ? `${s.tickMsAvg.toFixed(2)} avg / ${s.tickMsMax.toFixed(2)} max ms` : "–"],
      ["Msgs out / in", `${this.conn.sentRate.perSecond()} / ${this.conn.recvRate.perSecond()} per s`],
      ["Bandwidth in", `${(this.conn.bytesInPerSecond() / 1024).toFixed(1)} KB/s`],
      ["Inputs not yet acked", `${this.seq - acked}  (sent #${this.seq}, server at #${acked})`],
      ["Stale snapshots dropped", String(this.staleSnapshots)],
      ["Netsim dropped out / in", `${sim.droppedOut} / ${sim.droppedIn}`],
      ["Players online", s ? String(s.players) : String(this.players.length)],
      ["FPS", String(this.fps)],
    ];
    if (this.lastError) rows.push(["Last server error", this.lastError]);
    renderOverlay(document.querySelector("#overlay")!, rows);
  }
}

/** The client has its own copy of the sim constants; warn loudly if they drift. */
function checkConfig(w: WelcomeMsg): void {
  const ok =
    w.tickRate === TICK_RATE &&
    w.arenaWidth === ARENA_WIDTH &&
    w.arenaHeight === ARENA_HEIGHT &&
    w.playerRadius === PLAYER_RADIUS &&
    w.playerSpeed === PLAYER_SPEED;
  if (!ok) console.error("Client/server sim config mismatch", w);
}

// ---- Join screen ----
const form = document.querySelector<HTMLFormElement>("#join")!;
const nameInput = document.querySelector<HTMLInputElement>("#name")!;
nameInput.value = localStorage.getItem("lagless.name") ?? `Player${Math.floor(Math.random() * 900 + 100)}`;
form.addEventListener("submit", (e) => {
  e.preventDefault();
  const name = nameInput.value.trim();
  localStorage.setItem("lagless.name", name);
  form.remove();
  const client = new NaiveClient(name);
  // Dev-only handle for poking at the client from the browser console (stripped in builds).
  if (import.meta.env.DEV) (window as unknown as { lagless: NaiveClient }).lagless = client;
});
