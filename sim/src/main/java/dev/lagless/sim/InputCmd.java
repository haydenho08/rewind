package dev.lagless.sim;

/**
 * One input command: "during my tick number {@code seq}, these keys were held".
 *
 * <p>Valve calls this a "user command" (usercmd); Gambetta calls it an input. Each command
 * represents exactly {@link SimConfig#DT} seconds of movement, so the server never has to
 * trust a client-supplied duration (a classic speed-hack vector).
 *
 * <p>The sequence number lets the server ignore duplicates and stale commands now, and lets
 * the client know which of its inputs the server has processed in Stage 2 (reconciliation).
 *
 * @param seq  strictly increasing per client, starting at 1
 * @param keys bitmask of {@link Keys}
 */
public record InputCmd(int seq, int keys) {
    public InputCmd {
        if (seq < 1) throw new IllegalArgumentException("seq must be >= 1, was " + seq);
        if (!Keys.isValid(keys)) throw new IllegalArgumentException("invalid keys mask " + keys);
    }
}
