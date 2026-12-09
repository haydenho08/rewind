import { ARENA_HEIGHT, ARENA_WIDTH, PLAYER_RADIUS } from "./sim/config";
import type { Vec } from "./sim/movement";

export type DrawnPlayer = { id: number; name: string; x: number; y: number; mine: boolean };

/** Draws the arena and players. World units are scaled to fit the canvas. */
export class Renderer {
  private ctx: CanvasRenderingContext2D;

  constructor(private canvas: HTMLCanvasElement) {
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
   * player should appear (predicted, interpolated or raw).
   * @param players  what to draw this frame
   * @param ghosts   dashed outlines at the latest raw snapshot positions (debug)
   */
  draw(players: readonly DrawnPlayer[], ghosts: readonly Vec[]): void {
    const { ctx, canvas } = this;
    const s = canvas.width / ARENA_WIDTH;
    ctx.setTransform(s, 0, 0, s, 0, 0);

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

    ctx.setLineDash([4, 4]);
    ctx.lineWidth = 2;
    ctx.strokeStyle = "#ff6b6b";
    for (const g of ghosts) {
      ctx.beginPath();
      ctx.arc(g.x, g.y, PLAYER_RADIUS, 0, Math.PI * 2);
      ctx.stroke();
    }
    ctx.setLineDash([]);

    ctx.textAlign = "center";
    ctx.font = "13px system-ui, sans-serif";
    for (const p of players) {
      const mine = p.mine;
      ctx.beginPath();
      ctx.arc(p.x, p.y, PLAYER_RADIUS, 0, Math.PI * 2);
      ctx.fillStyle = colorFor(p.id);
      ctx.fill();
      if (mine) {
        ctx.lineWidth = 3;
        ctx.strokeStyle = "#ffffff";
        ctx.stroke();
      }
      ctx.fillStyle = mine ? "#ffffff" : "#aab4c3";
      ctx.fillText(mine ? `${p.name} (you)` : p.name, p.x, p.y - PLAYER_RADIUS - 8);
    }
  }
}

/** Stable, well-spread colours: golden-angle hue steps per player id. */
function colorFor(id: number): string {
  return `hsl(${(id * 137.508) % 360} 70% 58%)`;
}
