package dev.lagless.server.protocol;

/**
 * The last {@link #CAPACITY} snapshot states, by tick, in a ring buffer. The server uses it
 * for delta baselines and lag compensation; a client (the Java bot) uses it to decode deltas.
 * Not thread-safe: owned by one thread (the game loop, or the bot's connection).
 */
public final class SnapshotHistory {
    /** 64 ticks, about 2 s: longer than any baseline or rewind we accept. */
    public static final int CAPACITY = 64;

    private final SnapshotState[] ring = new SnapshotState[CAPACITY];

    public void record(SnapshotState s) {
        ring[slot(s.tick())] = s;
    }

    /** The state at {@code tick}, or null if it was never recorded or has been overwritten. */
    public SnapshotState get(long tick) {
        if (tick <= 0) return null;
        SnapshotState s = ring[slot(tick)];
        return s != null && s.tick() == tick ? s : null;
    }

    private static int slot(long tick) {
        return (int) Math.floorMod(tick, (long) CAPACITY);
    }
}
