package dev.lagless.server.game;

import java.util.concurrent.atomic.LongAdder;

/**
 * Counters written from many threads (every event loop + the game loop). LongAdder is built
 * for exactly this: many writers, rare readers, no lock contention.
 */
public final class ServerMetrics {
    private static final com.sun.management.OperatingSystemMXBean OS =
            (com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean();

    /** This JVM's recent CPU use as a percentage of the whole machine (all cores), or -1. */
    public static double processCpuPercent() {
        double load = OS.getProcessCpuLoad();
        return load < 0 ? -1 : load * 100;
    }

    public final LongAdder messagesIn = new LongAdder();
    public final LongAdder inputsRateLimited = new LongAdder();
    public final LongAdder protocolViolations = new LongAdder();
    public final LongAdder inputsStale = new LongAdder();
    public final LongAdder snapshotsDropped = new LongAdder();
}
