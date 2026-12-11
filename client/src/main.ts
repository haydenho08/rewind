import "./style.css";
import { Connection, type CloseInfo } from "./net/connection";
import type { PlayerSnap, ServerMsg, ShotSnap, StatsMsg, WelcomeMsg, WireCmd } from "./net/protocol";
import { KeyboardInput, MouseInput } from "./input";
import { Predictor } from "./prediction";
import { TICK_MS, ServerClock } from "./interp/clock";
import { EntityInterpolator, type InterpolationStats } from "./interp/interpolation";
import { Renderer, type DrawnPlayer, type HitboxDebug, type Tracer } from "./render";
import { loadSettings, playSettings, saveSettings } from "./settings";
import {
  ARENA_HEIGHT,
  ARENA_WIDTH,
  DT,
  FIRE,
  FIRE_COOLDOWN_CMDS,
  MAX_HEALTH,
  PLAYER_RADIUS,
  PLAYER_SPEED,
  POSITION_SCALE,
  RESPAWN_TICKS,
  SHOT_RANGE,
  TICK_RATE,
} from "./sim/config";
import { trace } from "./sim/hitscan";
import { step, type Vec } from "./sim/movement";
import { mountNetcodePanel, mountNetPanel, renderOverlay, renderScoreboard } from "./ui/debug";

/**
 * ?debug in the URL turns on the netcode lab: the stats overlay, the technique toggles, the
 * network simulator and the hit-judgement drawing. Without it, it's just the game.
 */
const DEBUG = new URLSearchParams(location.search).has("debug");
/** WebSocket close code the server sends when it shuts down for a deploy ("Service Restart"). */
const CLOSE_SERVICE_RESTART = 1012;

const TRACER_MS = 150;
const HITBOX_MS = 1500;
/** The overlay's averages cover the last this-many values. */
const STATS_WINDOW = 50;
/** Recent commands repeated in each input message (input redundancy). */
const REDUNDANT_CMDS = 3;

/** What our screen showed when we fired one of our shots, kept until the server judges it. */
type MyShot = { seen: Map<number, Vec>; clientHit: number | null };

/**
 * The game client.
 *
 * Every 1/30 s it samples the keyboard and mouse into a numbered input command, sends it to
 * the server, and immediately applies it to its own player through the Predictor (Stage 2).
 * When a snapshot arrives, the Predictor reconciles our player with the server's
 * authoritative state, and every snapshot also goes into the EntityInterpolator, which draws
 * OTHER players about 100 ms in the past, blended between snapshots (Stage 3).
 *
 * So each frame shows two timelines at once: our own player in the predicted present, and
 * everyone else in the interpolated past. Stage 4's lag compensation settles that mismatch
 * when you shoot: each shot carries the render tick you were looking at, and the server
 * rewinds the other players to it before testing the hit.
 */
class GameClient {
  private conn: Connection;
  private input = new KeyboardInput();
  private mouse: MouseInput;
  private renderer: Renderer;
  private settings = DEBUG ? loadSettings() : playSettings();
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
  /** The last of our input seqs the server has applied (from each snapshot's header). */
  private lastAck = 0;
  /** Snapshot sizes over the last second, full vs delta (Stage 5). */
  private snapshotSizes: { t: number; bytes: number; full: boolean }[] = [];
  /** The last few commands sent, oldest first, repeated in the next messages. */
  private recentCmds: WireCmd[] = [];
  private rttMs: number | null = null;
  private serverStats: StatsMsg | null = null;
  private lastError = "";
  private status = "Connecting…";
  /** While disconnected: why, and when Connection will try again (for a live countdown). */
  private dropReason = "";
  private retryAt: number | null = null;
  private frames = 0;
  private fps = 0;

  // ---- Stage 4: combat ----
  /** Commands until we may fire again: the same count the server keeps, so our tracers match its shots. */
  private cooldown = 0;
  private alive = true;
  private deathTick = 0;
  private killedBy: string | null = null;
  /** Other players as drawn in the most recent frame: what we were looking at when we fire. */
  private lastDrawnOthers: DrawnPlayer[] = [];
  private tracers: (Tracer & { born: number })[] = [];
  /** Other players' shots wait here until render time reaches their tick, so they line up with the shooter. */
  private remoteShots: { tick: number; shot: ShotSnap }[] = [];
  private hitboxes: (Omit<HitboxDebug, "age"> & { born: number })[] = [];
  private myShots = new Map<number, MyShot>();
  private lastHitAt = -Infinity;
  private combat = {
    fired: 0,
    serverHits: 0,
    /** Shots the server has judged, and how many of those our screen called the same way. */
    judged: 0,
    agreed: 0,
    hitboxError: [] as number[],
    rewindMs: [] as number[],
    victimMoved: [] as number[],
  };

  constructor(private name: string) {
    this.renderer = new Renderer(document.querySelector<HTMLCanvasElement>("#game")!);
    this.mouse = new MouseInput(this.renderer.canvas, ARENA_WIDTH, ARENA_HEIGHT);
    this.conn = new Connection(Connection.defaultUrl());
    if (DEBUG) {
      mountNetcodePanel(document.querySelector("#netcode")!, this.settings, () => saveSettings(this.settings));
      mountNetPanel(document.querySelector("#netsim")!, this.conn.sim);
    }

    this.conn.onOpen = () => {
      this.status = "Joining…";
      this.retryAt = null;
      // ?room=3 in the URL joins a specific room (to play with friends); otherwise any room.
      const room = Number(new URLSearchParams(location.search).get("room"));
      this.conn.send(Number.isInteger(room) && room > 0 ? { t: "join", name: this.name, room } : { t: "join", name: this.name });
    };
    this.conn.onClose = (info) => this.onDisconnect(info);
    this.conn.onMessage = (m) => this.handle(m);

    // Input sampling at the tick rate: one command = one tick of held keys.
    setInterval(() => this.sampleInput(), 1000 / TICK_RATE);
    // RTT probe. Answered by the server's network thread, so it measures the network only.
    setInterval(() => this.conn.isOpen && this.conn.send({ t: "ping", c: performance.now() }), 500);
    setInterval(() => this.updateOverlay(), 250);
    setInterval(() => this.updateScoreboard(), 500);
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
      this.drawFrame(performance.now());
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
    this.lastDrawnOthers = out.filter((p) => p.hp > 0);

    // Our own player last, so it is drawn on top: predicted present (Stage 2).
    const me = this.players.find((p) => p.id === this.myId);
    const local = this.predictor.position;
    if (me) out.push({ ...me, ...(local ?? {}), mine: true });
    return out;
  }

  private drawFrame(now: number): void {
    // Players who are down are hidden, except ourselves (drawn faded where we fell).
    const players = this.playersToDraw(now).filter((p) => p.mine || p.hp > 0);

    // Other players' tracers appear when render time reaches the tick they were fired in.
    const showUpTo = this.settings.interpolation && this.clock.ready ? this.renderTick : Infinity;
    while (this.remoteShots.length > 0 && this.remoteShots[0]!.tick <= showUpTo) {
      const s = this.remoteShots.shift()!.shot;
      this.tracers.push({ x1: s.x1, y1: s.y1, x2: s.x2, y2: s.y2, age: 0, mine: false, born: now });
    }
    this.tracers = this.tracers.filter((t) => now - t.born < TRACER_MS);
    this.hitboxes = this.hitboxes.filter((h) => now - h.born < HITBOX_MS);

    const me = players.find((p) => p.mine);
    const remaining = Math.max(0, (this.deathTick + RESPAWN_TICKS - this.lastTick) / TICK_RATE);
    this.renderer.draw({
      players,
      ghosts: this.ghosts(),
      tracers: this.tracers.map((t) => ({ ...t, age: (now - t.born) / TRACER_MS })),
      hitboxes: this.settings.showHitboxes ? this.hitboxes.map((h) => ({ ...h, age: (now - h.born) / HITBOX_MS })) : [],
      aim: me && this.alive && this.mouse.world ? { from: me, to: this.mouse.world } : null,
      hitMarker: now - this.lastHitAt < 400 ? (now - this.lastHitAt) / 400 : null,
      banner: this.myId === null ? this.statusText : me && !this.alive ? `Eliminated by ${this.killedBy ?? "?"}. Respawning in ${remaining.toFixed(1)} s` : null,
    });
  }

  private ghosts(): Vec[] {
    if (!this.settings.showServerGhost) return [];
    return this.players.map((p) => ({ x: p.x, y: p.y }));
  }

  private handle(m: ServerMsg): void {
    switch (m.t) {
      case "welcome":
        this.myId = m.id;
        this.status = "Connected";
        this.conn.markHealthy();
        checkConfig(m);
        break;
      case "snapshot": {
        // Interpolation wants EVERY snapshot, even late ones: a late snapshot is still useful
        // if it is ahead of render time. (Skip until we know our id, so we never track ourselves.)
        if (this.myId !== null) {
          this.clock.observe(m.tick, performance.now());
          this.interp.push(m.tick, m.players.filter((p) => p.id !== this.myId));
          // Shot events happen once: handle them from every snapshot, late ones included.
          for (const s of m.shots ?? []) this.onShot(m.tick, s, m.players);
        }
        // For everything else (our own reconciliation, raw rendering), an older snapshot than
        // the one we already have would move things backwards, so we drop it.
        if (m.tick <= this.lastTick) {
          this.staleSnapshots++;
          return;
        }
        this.lastTick = m.tick;
        this.players = m.players;
        this.lastAck = m.ack;
        this.snapshotSizes.push({ t: performance.now(), bytes: m.bytes, full: m.baseline === 0 });
        const me = m.players.find((p) => p.id === this.myId);
        if (me) {
          this.myServerPos = { x: me.x, y: me.y };
          const alive = me.hp > 0;
          if (!alive && this.alive) this.deathTick = m.tick;
          if (alive && !this.alive) this.cooldown = 0; // the server resets it on respawn
          this.alive = alive;
          // Server reconciliation: `me.seq` is the last of our inputs the server applied.
          this.predictor.onServerState(this.myServerPos, m.ack, alive);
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

  /**
   * The socket dropped; Connection is already scheduling a reconnect. Say why on screen, and
   * forget everything tied to the old server session: the next one gives us a new player id,
   * new input seqs and new snapshot baselines.
   */
  private onDisconnect(info: CloseInfo): void {
    if (info.code === CLOSE_SERVICE_RESTART) this.dropReason = "Server is restarting for an update.";
    else if (this.lastError.endsWith(" full")) this.dropReason = `The ${this.lastError.replace(" full", "")} is full.`;
    else this.dropReason = "Connection lost.";
    this.retryAt = performance.now() + info.retryInMs;
    this.lastError = "";
    this.resetSession();
  }

  /** The status line, with a live countdown while we wait to reconnect. */
  private get statusText(): string {
    if (this.retryAt === null) return this.status;
    const secs = Math.ceil((this.retryAt - performance.now()) / 1000);
    return `${this.dropReason} Reconnecting${secs > 0 ? ` in ${secs} s` : ""}…`;
  }

  private resetSession(): void {
    this.myId = null;
    this.players = [];
    this.myServerPos = null;
    this.lastTick = -1;
    this.seq = 0;
    this.lastAck = 0;
    this.recentCmds = [];
    this.predictor = new Predictor(this.settings);
    this.interp = new EntityInterpolator();
    this.clock = new ServerClock();
    this.renderTick = 0;
    this.interpStatsPrev = { interpolated: 0, extrapolated: 0, held: 0, lateInserted: 0 };
    this.cooldown = 0;
    this.alive = true;
    this.killedBy = null;
    this.lastDrawnOthers = [];
    this.tracers = [];
    this.remoteShots = [];
    this.hitboxes = [];
    this.myShots.clear();
    this.serverStats = null;
    this.rttMs = null;
  }

  private sampleInput(): void {
    if (this.myId === null || !this.conn.isOpen) return;
    let keys = this.input.keys();
    const pos = this.predictor.position;

    // Fire rate: the same rule as the server's PlayerState.apply (count down, then check), per
    // command, so we only draw a tracer for a shot the server will also fire.
    if (this.alive && this.cooldown > 0) this.cooldown--;
    const aimAt = this.mouse.world;
    const firing = this.alive && this.mouse.down && aimAt !== null && pos !== null && this.cooldown === 0;
    if (firing) {
      keys |= FIRE;
      this.cooldown = FIRE_COOLDOWN_CMDS;
    }

    const cmd = { seq: ++this.seq, keys };
    const wire: WireCmd = { ...cmd };
    if (firing) {
      // The server moves us by this command first, then fires from there: aim from the same spot.
      const from = step(pos.x, pos.y, keys, DT);
      // Rounded to float32 now, because that's what goes on the wire: our predicted tracer and
      // the server's shot then use the identical angle.
      const aim = Math.fround(Math.atan2(aimAt.y - from.y, aimAt.x - from.x));
      wire.aim = aim;
      // Lag compensation: tell the server which moment we were looking at.
      if (this.settings.lagCompensation) wire.view = Math.max(0, this.viewTick());
      this.onLocalShot(cmd.seq, from, aim);
    }
    // Input redundancy: if the message carrying a command is lost, the next one carries it
    // again. The server keeps only seqs it hasn't seen, so repeats are harmless.
    const backups = this.settings.inputRedundancy ? this.recentCmds : [];
    this.conn.sendInput([...backups, wire]);
    this.recentCmds = [...this.recentCmds, wire].slice(-REDUNDANT_CMDS);
    // Client-side prediction: don't wait for the server, apply it to ourselves now.
    this.predictor.applyLocalInput(cmd);
  }

  /** The server tick that other players were drawn at in the last frame. */
  private viewTick(): number {
    return this.settings.interpolation && this.clock.ready ? this.renderTick : this.lastTick;
  }

  /**
   * Our own shot, the instant we fire. The tracer is PREDICTED (drawn now, against what's on
   * our screen); whether it actually hits is the server's call, which arrives an RTT later.
   */
  private onLocalShot(seq: number, from: Vec, aim: number): void {
    const hit = trace(from.x, from.y, aim, SHOT_RANGE, this.myId!, this.lastDrawnOthers);
    const dist = hit ? hit.distance : SHOT_RANGE;
    const end = { x: from.x + Math.cos(aim) * dist, y: from.y + Math.sin(aim) * dist };
    this.tracers.push({ x1: from.x, y1: from.y, x2: end.x, y2: end.y, age: 0, mine: true, born: performance.now() });
    this.myShots.set(seq, {
      seen: new Map(this.lastDrawnOthers.map((p) => [p.id, { x: p.x, y: p.y }])),
      clientHit: hit ? hit.targetId : null,
    });
    // Bounded: a shot whose snapshot was lost is never judged, so don't keep it forever.
    if (this.myShots.size > 64) this.myShots.delete(this.myShots.keys().next().value!);
    this.combat.fired++;
  }

  /** A shot the server resolved: someone else's (queue its tracer) or ours (compare with our screen). */
  private onShot(tick: number, s: ShotSnap, players: readonly PlayerSnap[]): void {
    if (s.kill && s.hit === this.myId) this.killedBy = players.find((p) => p.id === s.by)?.name ?? "?";
    if (s.by !== this.myId) {
      this.remoteShots.push({ tick, shot: s });
      this.remoteShots.sort((a, b) => a.tick - b.tick);
      return;
    }

    const mine = this.myShots.get(s.seq);
    this.myShots.delete(s.seq);
    const c = this.combat;
    if (mine) {
      c.judged++;
      if ((mine.clientHit ?? 0) === (s.hit ?? 0)) c.agreed++;
    }
    if (s.rw !== undefined) pushWindow(c.rewindMs, s.rw);
    if (s.hit === undefined) return;

    c.serverHits++;
    this.lastHitAt = performance.now();
    const server = { x: s.hx!, y: s.hy! };
    const now = { x: s.nx!, y: s.ny! };
    const client = mine?.seen.get(s.hit) ?? null;
    if (client) pushWindow(c.hitboxError, Math.hypot(client.x - server.x, client.y - server.y));
    pushWindow(c.victimMoved, Math.hypot(now.x - server.x, now.y - server.y));
    this.hitboxes.push({ client, server, now, born: performance.now() });
  }

  private updateOverlay(): void {
    if (!DEBUG) {
      // Normal play: just enough to know the connection is healthy.
      const s = this.serverStats;
      renderOverlay(document.querySelector("#overlay")!, [
        ["Status", this.statusText],
        ["Ping", this.rttMs === null ? "–" : `${Math.round(this.rttMs)} ms`],
        ["Room", s ? `#${s.room}, ${s.players} playing` : "–"],
      ]);
      return;
    }
    const acked = this.lastAck;
    const now = performance.now();
    this.snapshotSizes = this.snapshotSizes.filter((s) => s.t >= now - 1000);
    const sizes = this.snapshotSizes;
    const avgBytes = sizes.length ? Math.round(sizes.reduce((a, s) => a + s.bytes, 0) / sizes.length) : 0;
    const fulls = sizes.filter((s) => s.full).length;
    const s = this.serverStats;
    const sim = this.conn.sim;
    const pred = this.predictor;
    const mode = !this.settings.prediction
      ? "naive (server only)"
      : this.settings.reconciliation
        ? "prediction + reconciliation"
        : "prediction only";
    const rows: [string, string][] = [
      ["Status", this.statusText],
      ["Netcode", mode],
      ["Ping (RTT)", this.rttMs === null ? "–" : `${Math.round(this.rttMs)} ms`],
      ["Server tick rate", s ? `${s.tickRate.toFixed(1)} /s` : "–"],
      ["Server tick time", s ? `${s.tickMsAvg.toFixed(2)} avg / ${s.tickMsMax.toFixed(2)} max ms` : "–"],
      ["Room", s ? `#${s.room}, ${s.players} players, sending ${(s.bytesOut / 1024).toFixed(1)} KB/s` : "–"],
      ["Server CPU", s && s.cpuPct >= 0 ? `${s.cpuPct.toFixed(1)}% of all cores` : "–"],
      ["Msgs out / in", `${this.conn.sentRate.perSecond()} / ${this.conn.recvRate.perSecond()} per s`],
      ["Bandwidth in / out", `${(this.conn.bytesInPerSecond() / 1024).toFixed(1)} / ${(this.conn.bytesOutPerSecond() / 1024).toFixed(1)} KB/s`],
      ["Snapshot size (avg 1 s)", `${avgBytes} B, ${sizes.length - fulls} delta / ${fulls} full`],
      ["Undecodable deltas", `${this.conn.snapshots.undecodable} (baseline lost)`],
      ["Inputs not yet acked", `${pred.pendingCount}  (sent #${this.seq}, server at #${acked})`],
      ["Prediction corrections", `${pred.corrections}  (last ${pred.lastCorrection.toFixed(2)} units)`],
      ["Server refused inputs", s ? `${s.inputsRateLimited} rate-limited / ${s.inputsStale} stale` : "–"],
      ["Out-of-order snapshots", String(this.staleSnapshots)],
      ...this.interpRows(),
      ...this.combatRows(),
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

  private combatRows(): [string, string][] {
    const c = this.combat;
    const pct = (n: number, d: number) => (d === 0 ? "–" : `${Math.round((n / d) * 100)}%`);
    const avg = (xs: number[]) => (xs.reduce((a, b) => a + b, 0) / xs.length).toFixed(1);
    return [
      ["Lag compensation", this.settings.lagCompensation ? "on" : "off (server uses present positions)"],
      ["Shots / server hits", `${c.fired} / ${c.serverHits} (${pct(c.serverHits, c.fired)})`],
      ["Screen agreed with server", `${pct(c.agreed, c.judged)} of ${c.judged} shots`],
      ["Server rewound (avg)", c.rewindMs.length ? `${avg(c.rewindMs)} ms` : "–"],
      ["Your view vs server hitbox", c.hitboxError.length ? `${avg(c.hitboxError)} units avg` : "–"],
      ["Victim had moved on by", c.victimMoved.length ? `${avg(c.victimMoved)} units avg` : "–"],
    ];
  }

  private updateScoreboard(): void {
    renderScoreboard(
      document.querySelector("#scoreboard")!,
      this.players.map((p) => ({ name: p.name, kills: p.k, deaths: p.d, mine: p.id === this.myId })),
    );
  }
}

/** Appends to a rolling window of the last STATS_WINDOW values. */
function pushWindow(xs: number[], v: number): void {
  xs.push(v);
  if (xs.length > STATS_WINDOW) xs.shift();
}

/** The client has its own copy of the sim constants; warn loudly if they drift. */
function checkConfig(w: WelcomeMsg): void {
  const ok =
    w.tickRate === TICK_RATE &&
    w.arenaWidth === ARENA_WIDTH &&
    w.arenaHeight === ARENA_HEIGHT &&
    w.playerRadius === PLAYER_RADIUS &&
    w.playerSpeed === PLAYER_SPEED &&
    w.maxHealth === MAX_HEALTH &&
    w.fireCooldown === FIRE_COOLDOWN_CMDS &&
    w.shotRange === SHOT_RANGE &&
    w.respawnTicks === RESPAWN_TICKS &&
    w.positionScale === POSITION_SCALE;
  if (!ok) console.error("Client/server sim config mismatch", w);
}

// ---- Page chrome: normal game vs netcode lab ----
function linkTo(debug: boolean): string {
  const q = new URLSearchParams(location.search);
  if (debug) q.set("debug", "");
  else q.delete("debug");
  const query = q.toString().replace(/=(&|$)/g, "$1"); // "?debug" rather than "?debug="
  return query ? `?${query}` : location.pathname;
}
const about = document.querySelector<HTMLElement>("#about")!;
const repo = `<a href="https://github.com/haydenho08/rewind" target="_blank" rel="noopener">how it works</a>`;
if (DEBUG) {
  about.innerHTML = `<h2>Netcode lab</h2><p>Switch techniques off and add lag to see what each one does.
    <a href="${linkTo(false)}">Back to the game</a> · ${repo}</p>`;
} else {
  document.querySelector("#netcode")!.remove();
  document.querySelector("#netsim")!.remove();
  about.innerHTML = `<h2>About</h2><p>A multiplayer netcode demo: client-side prediction, entity
    interpolation and lag compensation on an authoritative server.
    <a href="${linkTo(true)}">Open the netcode lab</a> to see the numbers and switch them off, or read ${repo}.</p>`;
}

// ---- Join screen ----
const form = document.querySelector<HTMLFormElement>("#join")!;
const nameInput = document.querySelector<HTMLInputElement>("#name")!;
nameInput.value = localStorage.getItem("rewind.name") ?? `Player${Math.floor(Math.random() * 900 + 100)}`;
form.addEventListener("submit", (e) => {
  e.preventDefault();
  const name = nameInput.value.trim();
  localStorage.setItem("rewind.name", name);
  form.remove();
  const client = new GameClient(name);
  // Dev-only handle for poking at the client from the browser console (stripped in builds).
  if (import.meta.env.DEV) (window as unknown as { rewind: GameClient }).rewind = client;
});
