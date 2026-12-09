import { PLAYER_RADIUS } from "./config";

/**
 * TypeScript port of sim/.../Hitscan.java. The client uses it only for a PREDICTED tracer
 * (where the shot looks like it ends on your screen, drawn instantly). Damage is decided by
 * the server alone; this never hurts anyone.
 */
export type Target = { id: number; x: number; y: number };
export type Hit = { targetId: number; distance: number };

/** Distance along the ray (o, unit d) to the circle (c, r), or Infinity if it misses. */
export function rayCircle(ox: number, oy: number, dx: number, dy: number, cx: number, cy: number, r: number): number {
  const fx = ox - cx;
  const fy = oy - cy;
  const c = fx * fx + fy * fy - r * r;
  if (c <= 0) return 0; // origin already inside the circle
  const b = fx * dx + fy * dy;
  if (b > 0) return Infinity; // circle is behind us
  const disc = b * b - c;
  if (disc < 0) return Infinity; // ray passes beside it
  return -b - Math.sqrt(disc);
}

export function trace(ox: number, oy: number, aim: number, range: number, shooterId: number, targets: readonly Target[]): Hit | null {
  const dx = Math.cos(aim);
  const dy = Math.sin(aim);
  let best: Hit | null = null;
  for (const t of targets) {
    if (t.id === shooterId) continue;
    const dist = rayCircle(ox, oy, dx, dy, t.x, t.y, PLAYER_RADIUS);
    if (dist <= range && (best === null || dist < best.distance)) best = { targetId: t.id, distance: dist };
  }
  return best;
}
