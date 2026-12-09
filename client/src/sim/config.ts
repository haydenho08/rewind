// Mirrors server sim/src/main/java/dev/lagless/sim/SimConfig.java and Keys.java.
// The server also sends these values in its "welcome" message; the client checks they match.

export const TICK_RATE = 30;
export const DT = 1 / TICK_RATE;
export const ARENA_WIDTH = 1200;
export const ARENA_HEIGHT = 800;
export const PLAYER_RADIUS = 16;
export const PLAYER_SPEED = 225;
/** Positions are multiples of 1/POSITION_SCALE units (see SimConfig.POSITION_SCALE). */
export const POSITION_SCALE = 32;

export const Keys = {
  UP: 1,
  DOWN: 1 << 1,
  LEFT: 1 << 2,
  RIGHT: 1 << 3,
} as const;

// ---- Stage 4: combat (mirrors SimConfig; also checked against "welcome") ----
export const FIRE = 1 << 4;
export const MAX_HEALTH = 100;
export const SHOT_DAMAGE = 25;
export const SHOT_RANGE = 1000;
/** Commands between shots (6 = 0.2 s = 5 shots/s). Counted in commands, like the server. */
export const FIRE_COOLDOWN_CMDS = 6;
export const RESPAWN_TICKS = 60;
