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

    /**
     * Movement speed in world units per second. 225 makes one straight step exactly 7.5 units,
     * which is representable at {@link #POSITION_SCALE} (7.5 = 240/32).
     */
    public static final double PLAYER_SPEED = 225;

    /**
     * Positions are snapped to multiples of 1/POSITION_SCALE units (Stage 5). The binary
     * protocol sends x and y as 16-bit integers (x * 32 fits: 1184 * 32 = 37888 < 65535), and
     * because the SIMULATION itself works at this precision, the client receives exactly the
     * state the server has. Quantizing only on the wire would break prediction: the client's
     * replay would start from a rounded position and never match the server bit for bit.
     */
    public static final int POSITION_SCALE = 32;

    public static final int MAX_NAME_LENGTH = 16;

    // ---- Stage 4: combat ----

    public static final int MAX_HEALTH = 100;

    /** Four hits to eliminate someone. */
    public static final int SHOT_DAMAGE = 25;

    /** Hitscan range in world units (the arena's diagonal is ~1440). */
    public static final double SHOT_RANGE = 1000;

    /**
     * Commands between shots: 6 commands = 0.2 s = 5 shots/s. Counted in COMMANDS the server
     * applied, not in seq numbers (a cheater could skip seqs) and not in wall-clock ticks (the
     * input jitter buffer sometimes applies two commands in one tick, which would make an
     * honest client's shots fail randomly).
     */
    public static final int FIRE_COOLDOWN_CMDS = 6;

    /** Ticks a player stays down before respawning: 60 ticks = 2 s. */
    public static final int RESPAWN_TICKS = 60;
}
