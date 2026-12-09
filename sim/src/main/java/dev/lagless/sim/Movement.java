package dev.lagless.sim;

/**
 * The movement rule, as a pure function: (position, keys, dt) -> new position.
 *
 * <p>Pure functions are the foundation for everything later: in Stage 2 the client runs the
 * exact same rule to predict its own movement, and reconciliation only works if both sides
 * compute bit-for-bit the same result from the same inputs. That is why this uses only
 * IEEE-754 double arithmetic (identical in Java and JavaScript), no randomness, no clocks
 * and no hidden state.
 */
public final class Movement {
    private Movement() {}

    /** 1/sqrt(2), so diagonal movement is not ~41% faster than straight movement. */
    static final double DIAGONAL = 1.0 / Math.sqrt(2.0);

    /** Returns the new {x, y} after holding {@code keys} for {@code dt} seconds. */
    public static double[] step(double x, double y, int keys, double dt) {
        int dx = 0;
        int dy = 0;
        if (Keys.has(keys, Keys.LEFT)) dx -= 1;
        if (Keys.has(keys, Keys.RIGHT)) dx += 1;
        if (Keys.has(keys, Keys.UP)) dy -= 1; // screen coordinates: y grows downwards
        if (Keys.has(keys, Keys.DOWN)) dy += 1;

        double scale = (dx != 0 && dy != 0) ? DIAGONAL : 1.0;
        double distance = SimConfig.PLAYER_SPEED * dt * scale;

        double nx = clamp(x + dx * distance, SimConfig.PLAYER_RADIUS,
                SimConfig.ARENA_WIDTH - SimConfig.PLAYER_RADIUS);
        double ny = clamp(y + dy * distance, SimConfig.PLAYER_RADIUS,
                SimConfig.ARENA_HEIGHT - SimConfig.PLAYER_RADIUS);
        return new double[] {nx, ny};
    }

    static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
