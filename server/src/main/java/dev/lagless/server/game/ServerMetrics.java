package dev.lagless.server.game;

import java.util.concurrent.atomic.LongAdder;

/**
 * Counters written from many threads (every event loop + the game loop). LongAdder is built
 * for exactly this: many writers, rare readers, no lock contention.
 */
public final class ServerMetrics {
    public final LongAdder messagesIn = new LongAdder();
    public final LongAdder inputsRateLimited = new LongAdder();
    public final LongAdder protocolViolations = new LongAdder();
    public final LongAdder inputsStale = new LongAdder();
    public final LongAdder snapshotsDropped = new LongAdder();
}
