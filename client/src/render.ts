import { ARENA_HEIGHT, ARENA_WIDTH, MAX_HEALTH, PLAYER_RADIUS } from "./sim/config";
import type { Vec } from "./sim/movement";

export type DrawnPlayer = { id: number; name: string; x: number; y: number; hp: number; mine: boolean };

/** A shot's line. `age` runs 0 -> 1 over its lifetime; `mine` = our own predicted tracer. */
export type Tracer = { x1: number; y1: number; x2: number; y2: number; age: number; mine: boolean };

/**
 * Lag-compensation debug for one of our hits (like Valve's sv_showlagcompensation):
 * where WE saw the victim when firing, where the SERVER rewound them to, and where they
 * really were on the server at that moment.
 */
export type HitboxDebug = { client: Vec | null; server: Vec; now: Vec; age: number };

export type Scene = {
  players: readonly DrawnPlayer[];
  /** Dashed outlines at the latest raw snapshot positions (debug). */
  ghosts: readonly Vec[];
  tracers: readonly Tracer[];
  hitboxes: readonly HitboxDebug[];
  /** Thin line from our player to the cursor. */
  aim: { from: Vec; to: Vec } | null;
  /** 0 -> 1 after one of our shots is confirmed as a hit by the server, else null. */
  hitMarker: number | null;
  /** Centered message, e.g. while waiting to respawn. */
  banner: string | null;
};

/** Draws the arena and players. World units are scaled to fit the canvas. */
export class Renderer {
  private ctx: CanvasRenderingContext2D;

  constructor(readonly canvas: HTMLCanvasElement) {
    const ctx = canvas.getContext("2d");
    if (!ctx) throw new Error("2D canvas not supported");
    this.ctx = ctx;
    window.addEventListener("resize", () => this.resize());
    this.resize();
  }

  private resize(): void {
    // Fit the arena's aspect ratio into the available space, at device pixel ratio.
    const parent = this.canvas.parentElement!;
    const scale = Math.min(parent.clientWidth / ARENA_WIDTH, parent.clientHeight / ARENA_HEIGHT);
    const cssW = Math.floor(ARENA_WIDTH * scale);
    const cssH = Math.floor(ARENA_HEIGHT * scale);
    const dpr = window.devicePixelRatio || 1;
    this.canvas.style.width = `${cssW}px`;
    this.canvas.style.height = `${cssH}px`;
    this.canvas.width = Math.floor(cssW * dpr);
    this.canvas.height = Math.floor(cssH * dpr);
  }

  /**
   * The renderer makes no netcode decisions: the client has already decided where each
   * player should appear (predicted, interpolated or raw) and which effects to show.
   */
  draw(scene: Scene): void {
    const { ctx, canvas } = this;
    const s = canvas.width / ARENA_WIDTH;
    ctx.setTransform(s, 0, 0, s, 0, 0);
    this.drawArena();

    ctx.setLineDash([4, 4]);
    ctx.lineWidth = 2;
    ctx.strokeStyle = "#ff6b6b";
    for (const g of scene.ghosts) circle(ctx, g, PLAYER_RADIUS, "stroke");
    ctx.setLineDash([]);

    if (scene.aim) {
      ctx.strokeStyle = "rgba(255,255,255,0.12)";
      ctx.lineWidth = 1;
      line(ctx, scene.aim.from, scene.aim.to);
    }

    for (const t of scene.tracers) {
      ctx.strokeStyle = t.mine ? `rgba(255,236,140,${1 - t.age})` : `rgba(255,160,90,${1 - t.age})`;
      ctx.lineWidth = 2;
      line(ctx, { x: t.x1, y: t.y1 }, { x: t.x2, y: t.y2 });
    }

    ctx.textAlign = "center";
    ctx.font = "13px system-ui, sans-serif";
    for (const p of scene.players) this.drawPlayer(p);

    this.drawHitboxes(scene.hitboxes);

    if (scene.hitMarker !== null) {
      // A brief "HIT" when the server confirms one of our shots.
      ctx.globalAlpha = 1 - scene.hitMarker;
      ctx.fillStyle = "#ffffff";
      ctx.font = "bold 16px system-ui, sans-serif";
      ctx.fillText("HIT", ARENA_WIDTH / 2, 30);
      ctx.globalAlpha = 1;
    }

    if (scene.banner) {
      ctx.fillStyle = "rgba(0,0,0,0.55)";
      ctx.fillRect(0, ARENA_HEIGHT / 2 - 34, ARENA_WIDTH, 68);
      ctx.fillStyle = "#ffffff";
      ctx.font = "bold 22px system-ui, sans-serif";
      ctx.fillText(scene.banner, ARENA_WIDTH / 2, ARENA_HEIGHT / 2 + 8);
    }
  }

  private drawArena(): void {
    const { ctx } = this;
    ctx.fillStyle = "#11151c";
    ctx.fillRect(0, 0, ARENA_WIDTH, ARENA_HEIGHT);
    ctx.strokeStyle = "#1c232e";
    ctx.lineWidth = 1;
    ctx.beginPath();
    for (let x = 0; x <= ARENA_WIDTH; x += 50) {
      ctx.moveTo(x, 0);
      ctx.lineTo(x, ARENA_HEIGHT);
    }
    for (let y = 0; y <= ARENA_HEIGHT; y += 50) {
      ctx.moveTo(0, y);
      ctx.lineTo(ARENA_WIDTH, y);
    }
    ctx.stroke();
  }

  private drawPlayer(p: DrawnPlayer): void {
    const { ctx } = this;
    const down = p.hp <= 0;
    ctx.globalAlpha = down ? 0.25 : 1;
    ctx.fillStyle = colorFor(p.id);
    circle(ctx, p, PLAYER_RADIUS, "fill");
    if (p.mine) {
      ctx.lineWidth = 3;
      ctx.strokeStyle = "#ffffff";
      circle(ctx, p, PLAYER_RADIUS, "stroke");
    }
    ctx.fillStyle = p.mine ? "#ffffff" : "#aab4c3";
    ctx.fillText(p.mine ? `${p.name} (you)` : p.name, p.x, p.y - PLAYER_RADIUS - 14);
    if (!down) {
      // Health bar above the player.
      const w = 32;
      ctx.fillStyle = "#3a1f24";
      ctx.fillRect(p.x - w / 2, p.y - PLAYER_RADIUS - 10, w, 4);
      ctx.fillStyle = p.hp > 50 ? "#5ad17a" : p.hp > 25 ? "#f0c04a" : "#ff5d5d";
      ctx.fillRect(p.x - w / 2, p.y - PLAYER_RADIUS - 10, (w * p.hp) / MAX_HEALTH, 4);
    }
    ctx.globalAlpha = 1;
  }

  private drawHitboxes(hitboxes: readonly HitboxDebug[]): void {
    const { ctx } = this;
    ctx.lineWidth = 2;
    for (const h of hitboxes) {
      ctx.globalAlpha = 1 - h.age;
      // Where the victim really was on the server when the shot landed (grey, dashed).
      ctx.setLineDash([3, 3]);
      ctx.strokeStyle = "#9aa4b2";
      circle(ctx, h.now, PLAYER_RADIUS, "stroke");
      line(ctx, h.server, h.now);
      ctx.setLineDash([]);
      // Server's rewound hitbox (blue) and our own view at the moment we fired (red).
      ctx.strokeStyle = "#4da3ff";
      circle(ctx, h.server, PLAYER_RADIUS + 2, "stroke");
      if (h.client) {
        ctx.strokeStyle = "#ff4d6d";
        circle(ctx, h.client, PLAYER_RADIUS - 2, "stroke");
      }
    }
    ctx.globalAlpha = 1;
  }
}

function circle(ctx: CanvasRenderingContext2D, c: Vec, r: number, mode: "fill" | "stroke"): void {
  ctx.beginPath();
  ctx.arc(c.x, c.y, r, 0, Math.PI * 2);
  if (mode === "fill") ctx.fill();
  else ctx.stroke();
}

function line(ctx: CanvasRenderingContext2D, a: Vec, b: Vec): void {
  ctx.beginPath();
  ctx.moveTo(a.x, a.y);
  ctx.lineTo(b.x, b.y);
  ctx.stroke();
}

/** Stable, well-spread colours: golden-angle hue steps per player id. */
function colorFor(id: number): string {
  return `hsl(${(id * 137.508) % 360} 70% 58%)`;
}
