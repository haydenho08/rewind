package dev.lagless.sim;

/**
 * Tunable constants for the simulation. Every number the client must agree on lives here
 * (the TypeScript client mirrors these in {@code client/src/sim/config.ts}; Stage 2 will
 * add a test that the two stay in sync).
 */
public final class SimConfig {
    private SimConfig() {}

    /** Server simulation rate. Valve calls this the "tickrate". */
    public static final int TICK_RATE = 30;

    /** Fixed timestep in seconds. Each input command moves a player for exactly this long. */
    public static final double DT = 1.0 / TICK_RATE;

    /** Arena size in world units (the client scales world units to canvas pixels). */
    public static final double ARENA_WIDTH = 1200;
    public static final double ARENA_HEIGHT = 800;

    public static final double PLAYER_RADIUS = 16;

    /** Movement speed in world units per second. */
    public static final double PLAYER_SPEED = 220;

    public static final int MAX_NAME_LENGTH = 16;
}
