import { ARENA_HEIGHT, ARENA_WIDTH, Keys, PLAYER_RADIUS, PLAYER_SPEED, POSITION_SCALE } from "./config";

/**
 * TypeScript port of sim/src/main/java/dev/lagless/sim/Movement.java.
 *
 * It must stay a line-by-line translation: same operations, in the same order, on IEEE-754
 * doubles (JavaScript numbers are doubles, like Java's `double`). Then both languages produce
 * bit-identical results, which movement.test.ts checks against shared/test-vectors.
 * Even reordering `a * b * c` to `a * (b * c)` could change the last bit.
 */
const DIAGONAL = 1.0 / Math.sqrt(2.0);

export type Vec = { x: number; y: number };

export function step(x: number, y: number, keys: number, dt: number): Vec {
  let dx = 0;
  let dy = 0;
  if (keys & Keys.LEFT) dx -= 1;
  if (keys & Keys.RIGHT) dx += 1;
  if (keys & Keys.UP) dy -= 1; // screen coordinates: y grows downwards
  if (keys & Keys.DOWN) dy += 1;

  const scale = dx !== 0 && dy !== 0 ? DIAGONAL : 1.0;
  const distance = PLAYER_SPEED * dt * scale;

  const nx = clamp(x + dx * distance, PLAYER_RADIUS, ARENA_WIDTH - PLAYER_RADIUS);
  const ny = clamp(y + dy * distance, PLAYER_RADIUS, ARENA_HEIGHT - PLAYER_RADIUS);
  return { x: quantize(nx), y: quantize(ny) };
}

/** Snaps to the wire precision (1/32 unit). Same operations as Movement.quantize in Java. */
export function quantize(v: number): number {
  return Math.round(v * POSITION_SCALE) / POSITION_SCALE;
}

function clamp(v: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, v));
}
