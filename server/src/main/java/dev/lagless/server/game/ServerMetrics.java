package dev.lagless.server.game;

import java.util.concurrent.atomic.LongAdder;

/**
 * Counters written from many threads (every event loop + the game loop). LongAdder is built
 * for exactly this: many writers, rare readers, no lock contention.
 */
public final class ServerMetrics {
    private static final com.sun.management.OperatingSystemMXBean OS =
            (com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean();
    private static volatile double cpuPercent = -1;

    /**
     * This JVM's CPU use over the last second, as a % of the whole machine (all cores), or -1
     * before the first sample. Just a volatile read: safe on a game thread.
     *
     * <p>Lesson learned (Stage 5 load test): this used to call {@code getProcessCpuLoad()}
     * directly from each room's stats code. On Windows that call takes 55-90 ms and calls are
     * serialized, so 16 rooms asking at once stalled EVERY game thread for ~1.1 s each second,
     * outside the part of the tick we timed. Anything slow or locking stays off game threads.
     */
    public static double processCpuPercent() {
        return cpuPercent;
    }

    /** Starts the daemon thread that samples CPU time once a second (cheap: ~1 us per read). */
    public static void startCpuSampler() {
        Thread t = new Thread(() -> {
            int cores = Runtime.getRuntime().availableProcessors();
            long lastCpu = OS.getProcessCpuTime();
            long lastWall = System.nanoTime();
            while (true) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
                long cpu = OS.getProcessCpuTime();
                long wall = System.nanoTime();
                if (cpu >= 0 && lastCpu >= 0) cpuPercent = 100.0 * (cpu - lastCpu) / ((wall - lastWall) * (double) cores);
                lastCpu = cpu;
                lastWall = wall;
            }
        }, "cpu-sampler");
        t.setDaemon(true);
        t.start();
    }

    public final LongAdder messagesIn = new LongAdder();
    public final LongAdder inputsRateLimited = new LongAdder();
    public final LongAdder protocolViolations = new LongAdder();
    public final LongAdder inputsStale = new LongAdder();
    public final LongAdder snapshotsDropped = new LongAdder();
}
