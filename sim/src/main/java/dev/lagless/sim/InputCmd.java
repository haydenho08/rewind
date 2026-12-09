package dev.lagless.sim;

/**
 * One input command: "during my tick number {@code seq}, these keys were held".
 *
 * <p>Valve calls this a "user command" (usercmd); Gambetta calls it an input. Each command
 * represents exactly {@link SimConfig#DT} seconds of movement, so the server never has to
 * trust a client-supplied duration (a classic speed-hack vector).
 *
 * <p>The sequence number lets the server ignore duplicates and stale commands, and lets the
 * client know which of its inputs the server has processed (reconciliation, Stage 2).
 *
 * <p>Stage 4 adds two fields for shooting, both only meaningful when {@link Keys#FIRE} is held:
 * <ul>
 *   <li>{@code aim}: direction of the shot in radians (screen coordinates, so +y is down).
 *   <li>{@code viewTick}: the fractional server tick at which the client was DRAWING other
 *       players when it fired (its entity-interpolation render time). The server rewinds the
 *       other players to this moment: lag compensation. {@code NaN} means "don't rewind".
 *       Valve's usercmd carries the same idea as {@code tick_count} plus the client's lerp.
 * </ul>
 * {@code NaN} is used as "absent" so the record stays a flat, allocation-free value.
 *
 * @param seq      strictly increasing per client, starting at 1
 * @param keys     bitmask of {@link Keys}
 * @param aim      shot direction in radians, |aim| <= {@link #MAX_AIM}
 * @param viewTick fractional server tick the shooter was looking at, or NaN
 */
public record InputCmd(int seq, int keys, double aim, double viewTick) {
    /**
     * Largest |aim|: pi rounded UP to float32. The binary protocol sends aim as a float, and
     * Math.atan2 can return exactly pi, which becomes 3.1415927 (slightly above Math.PI).
     */
    public static final double MAX_AIM = (float) Math.PI;

    public InputCmd {
        if (seq < 1) throw new IllegalArgumentException("seq must be >= 1, was " + seq);
        if (!Keys.isValid(keys)) throw new IllegalArgumentException("invalid keys mask " + keys);
        if (!(Math.abs(aim) <= MAX_AIM)) throw new IllegalArgumentException("aim out of range: " + aim);
        if (!Double.isNaN(viewTick) && !(viewTick >= 0 && Double.isFinite(viewTick))) {
            throw new IllegalArgumentException("invalid viewTick " + viewTick);
        }
    }

    /** A movement-only command (no shot). */
    public InputCmd(int seq, int keys) {
        this(seq, keys, 0, Double.NaN);
    }

    public boolean fires() {
        return Keys.has(keys, Keys.FIRE);
    }

    public boolean hasViewTick() {
        return !Double.isNaN(viewTick);
    }
}
