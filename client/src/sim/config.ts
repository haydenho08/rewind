// Mirrors server sim/src/main/java/dev/lagless/sim/SimConfig.java and Keys.java.
// The server also sends these values in its "welcome" message; the client checks they match.

export const TICK_RATE = 30;
export const DT = 1 / TICK_RATE;
export const ARENA_WIDTH = 1200;
export const ARENA_HEIGHT = 800;
export const PLAYER_RADIUS = 16;
export const PLAYER_SPEED = 220;

export const Keys = {
  UP: 1,
  DOWN: 1 << 1,
  LEFT: 1 << 2,
  RIGHT: 1 << 3,
} as const;
