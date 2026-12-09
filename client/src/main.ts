import "./style.css";
import { Connection } from "./net/connection";
import type { PlayerSnap, ServerMsg, StatsMsg, WelcomeMsg } from "./net/protocol";
import { KeyboardInput } from "./input";
import { Predictor } from "./prediction";
import { TICK_MS, ServerClock } from "./interp/clock";
import { EntityInterpolator, type InterpolationStats } from "./interp/interpolation";
import { Renderer, type DrawnPlayer } from "./render";
import { loadSettings, saveSettings } from "./settings";
import { ARENA_HEIGHT, ARENA_WIDTH, PLAYER_RADIUS, PLAYER_SPEED, TICK_RATE } from "./sim/config";
import type { Vec } from "./sim/movement";
import { mountNetcodePanel, mountNetPanel, renderOverlay } from "./ui/debug";

/**
 * The game client.
 *
 * Every 1/30 s it samples the keyboard into a numbered input command, sends it to the
 * server, and (Stage 2) immediately applies it to its own player through the Predictor.
 * When a snapshot arrives, the Predictor reconciles our player with the server's
 * authoritative state (Stage 2), and every snapshot also goes into the EntityInterpolator,
 * which draws OTHER players about 100 ms in the past, blended between snapshots (Stage 3).
 *
 * So each frame shows two timelines at once: our own player in the predicted present, and
 * everyone else in the interpolated past. Stage 4's lag compensation exists to settle
 * exactly that mismatch when you shoot.
 */
class GameClient {
  private conn: Connection;
  private input = new KeyboardInput();
  private renderer: Renderer;
  private settings = loadSettings();
  private predictor = new Predictor(this.settings);
  private interp = new EntityInterpolator();
  private clock = new ServerClock();
  /** Fractional server tick that remote players were last drawn at. */
  private renderTick = 0;
  private interpStatsPrev: InterpolationStats = { interpolated: 0, extrapolated: 0, held: 0, lateInserted: 0 };
  private interpStatsLastSecond: InterpolationStats = { ...this.interpStatsPrev };

  private myId: number | null = null;
  private players: PlayerSnap[] = [];
  /** Our own player's position in the latest snapshot (authoritative, but old). */
  private myServerPos: Vec | null = null;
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
    mountNetcodePanel(document.querySelector("#netcode")!, this.settings, () => saveSettings(this.settings));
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
    setInterval(() => this.sampleInput(), 1000 / TICK_RATE);
    // RTT probe. Answered by the server's network thread, so it measures the network only.
    setInterval(() => this.conn.isOpen && this.conn.send({ t: "ping", c: performance.now() }), 500);
    setInterval(() => this.updateOverlay(), 250);
    setInterval(() => {
      this.fps = this.frames;
      this.frames = 0;
      const s = this.interp.stats;
      const p = this.interpStatsPrev;
      this.interpStatsLastSecond = {
        interpolated: s.interpolated - p.interpolated,
        extrapolated: s.extrapolated - p.extrapolated,
        held: s.held - p.held,
        lateInserted: s.lateInserted - p.lateInserted,
      };
      this.interpStatsPrev = { ...s };
    }, 1000);

    const frame = () => {
      this.frames++;
      this.renderer.draw(this.playersToDraw(performance.now()), this.ghosts());
      requestAnimationFrame(frame);
    };
    requestAnimationFrame(frame);
  }

  /** Decides, for this frame, where every player appears. */
  private playersToDraw(nowMs: number): DrawnPlayer[] {
    const out: DrawnPlayer[] = [];

    // Other players: interpolated in the past (Stage 3), or raw from the latest snapshot.
    if (this.settings.interpolation && this.clock.ready) {
      this.interp.extrapolation = this.settings.extrapolation;
      this.renderTick = this.clock.tickAt(nowMs) - this.settings.interpDelayMs / TICK_MS;
      for (const e of this.interp.sample(this.renderTick)) out.push({ ...e, mine: false });
    } else {
      for (const p of this.players) if (p.id !== this.myId) out.push({ ...p, mine: false });
    }

    // Our own player last, so it is drawn on top: predicted present (Stage 2).
    const me = this.players.find((p) => p.id === this.myId);
    const local = this.predictor.position;
    if (me) out.push({ ...me, ...(local ?? {}), mine: true });
    return out;
  }

  private ghosts(): Vec[] {
    if (!this.settings.showServerGhost) return [];
    return this.players.map((p) => ({ x: p.x, y: p.y }));
  }

  private handle(m: ServerMsg): void {
    switch (m.t) {
      case "welcome":
        this.myId = m.id;
        this.status = "connected";
        checkConfig(m);
        break;
      case "snapshot": {
        // Interpolation wants EVERY snapshot, even late ones: a late snapshot is still useful
        // if it is ahead of render time. (Skip until we know our id, so we never track ourselves.)
        if (this.myId !== null) {
          this.clock.observe(m.tick, performance.now());
          this.interp.push(m.tick, m.players.filter((p) => p.id !== this.myId));
        }
        // For everything else (our own reconciliation, raw rendering), an older snapshot than
        // the one we already have would move things backwards, so we drop it.
        if (m.tick <= this.lastTick) {
          this.staleSnapshots++;
          return;
        }
        this.lastTick = m.tick;
        this.players = m.players;
        const me = m.players.find((p) => p.id === this.myId);
        if (me) {
          this.myServerPos = { x: me.x, y: me.y };
          // Server reconciliation: `me.seq` is the last of our inputs the server applied.
          this.predictor.onServerState(this.myServerPos, me.seq);
        }
        break;
      }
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

  private sampleInput(): void {
    if (this.myId === null || !this.conn.isOpen) return;
    const cmd = { seq: ++this.seq, keys: this.input.keys() };
    this.conn.send({ t: "input", ...cmd });
    // Client-side prediction: don't wait for the server, apply it to ourselves now.
    this.predictor.applyLocalInput(cmd);
  }

  private updateOverlay(): void {
    const me = this.players.find((p) => p.id === this.myId);
    const acked = me?.seq ?? 0;
    const s = this.serverStats;
    const sim = this.conn.sim;
    const pred = this.predictor;
    const mode = !this.settings.prediction
      ? "naive (server only)"
      : this.settings.reconciliation
        ? "prediction + reconciliation"
        : "prediction only";
    const rows: [string, string][] = [
      ["Status", this.status],
      ["Netcode", mode],
      ["Ping (RTT)", this.rttMs === null ? "–" : `${Math.round(this.rttMs)} ms`],
      ["Server tick rate", s ? `${s.tickRate.toFixed(1)} /s` : "–"],
      ["Server tick time", s ? `${s.tickMsAvg.toFixed(2)} avg / ${s.tickMsMax.toFixed(2)} max ms` : "–"],
      ["Msgs out / in", `${this.conn.sentRate.perSecond()} / ${this.conn.recvRate.perSecond()} per s`],
      ["Bandwidth in", `${(this.conn.bytesInPerSecond() / 1024).toFixed(1)} KB/s`],
      ["Inputs not yet acked", `${pred.pendingCount}  (sent #${this.seq}, server at #${acked})`],
      ["Prediction corrections", `${pred.corrections}  (last ${pred.lastCorrection.toFixed(2)} units)`],
      ["Server refused inputs", s ? `${s.inputsRateLimited} rate-limited / ${s.inputsStale} stale` : "–"],
      ["Out-of-order snapshots", String(this.staleSnapshots)],
      ...this.interpRows(),
      ["Netsim dropped out / in", `${sim.droppedOut} / ${sim.droppedIn}`],
      ["Players online", s ? String(s.players) : String(this.players.length)],
      ["FPS", String(this.fps)],
    ];
    if (this.lastError) rows.push(["Last server error", this.lastError]);
    renderOverlay(document.querySelector("#overlay")!, rows);
  }

  private interpRows(): [string, string][] {
    if (!this.settings.interpolation) return [["Entity interpolation", "off (raw snapshots)"]];
    if (!this.clock.ready || this.interp.trackCount === 0) return [["Entity interpolation", "no other players"]];
    const behindMs = (this.interp.newest - this.renderTick) * TICK_MS;
    const s = this.interpStatsLastSecond;
    const total = s.interpolated + s.extrapolated + s.held || 1;
    const pct = (n: number) => `${Math.round((n / total) * 100)}%`;
    return [
      ["Interp delay", `${this.settings.interpDelayMs} ms (${Math.round(behindMs)} ms behind newest)`],
      ["Snapshots buffered ahead", String(this.interp.bufferedAhead(this.renderTick))],
      ["Remote frames (last 1 s)", `${pct(s.interpolated)} interp / ${pct(s.extrapolated)} extrap / ${pct(s.held)} held`],
      ["Late snapshots used", String(this.interp.stats.lateInserted)],
    ];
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
  const client = new GameClient(name);
  // Dev-only handle for poking at the client from the browser console (stripped in builds).
  if (import.meta.env.DEV) (window as unknown as { lagless: GameClient }).lagless = client;
});
