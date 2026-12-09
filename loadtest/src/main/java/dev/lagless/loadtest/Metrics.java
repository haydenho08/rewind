package dev.lagless.loadtest;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;

/** Counters shared by every bot. Thread-safe; {@link #reset} starts the measurement window. */
final class Metrics {
    final LongAdder bytesIn = new LongAdder();
    final LongAdder bytesOut = new LongAdder();
    final LongAdder snapshots = new LongAdder();
    final LongAdder snapshotBytes = new LongAdder();
    final LongAdder fullSnapshots = new LongAdder();
    final LongAdder undecodable = new LongAdder();
    final LongAdder sendsSkipped = new LongAdder();
    final LongAdder errors = new LongAdder();
    final LongAdder disconnects = new LongAdder();
    final Histogram ackLatency = new Histogram();
    final LongAdder joinedCount = new LongAdder();

    /** One bot per room reports that room's server stats (they all receive the same ones). */
    private final Map<Integer, Bot> reporters = new ConcurrentHashMap<>();
    final Map<Integer, RoomStats> rooms = new ConcurrentHashMap<>();
    private volatile boolean measuring;

    void joined(Bot bot) {
        joinedCount.increment();
        reporters.putIfAbsent(bot.room, bot);
    }

    void serverStats(Bot bot, JsonNode m) {
        if (!measuring || reporters.get(bot.room) != bot) return;
        rooms.computeIfAbsent(bot.room, r -> new RoomStats()).add(m);
    }

    void reset() {
        for (LongAdder a : new LongAdder[] {bytesIn, bytesOut, snapshots, snapshotBytes, fullSnapshots, undecodable, sendsSkipped, errors}) a.reset();
        ackLatency.reset();
        rooms.clear();
        measuring = true;
    }

    void stop() {
        measuring = false;
    }

    /** Server-reported numbers for one room over the window. */
    static final class RoomStats {
        int samples;
        int players;
        double tickMsAvgSum;
        double tickMsMax;
        double tickRateMin = Double.MAX_VALUE;
        double bytesOutSum;
        double cpuSum;

        synchronized void add(JsonNode m) {
            samples++;
            players = m.get("players").asInt();
            tickMsAvgSum += m.get("tickMsAvg").asDouble();
            tickMsMax = Math.max(tickMsMax, m.get("tickMsMax").asDouble());
            tickRateMin = Math.min(tickRateMin, m.get("tickRate").asDouble());
            bytesOutSum += m.get("bytesOut").asDouble();
            cpuSum += m.get("cpuPct").asDouble();
        }
    }

    /** Latency histogram in 0.1 ms buckets up to 2 s (anything slower lands in the last one). */
    static final class Histogram {
        private static final int BUCKETS = 20_000;
        private final AtomicLongArray counts = new AtomicLongArray(BUCKETS);
        private final LongAdder total = new LongAdder();

        void record(long nanos) {
            int b = (int) Math.min(BUCKETS - 1, Math.max(0, nanos / 100_000));
            counts.incrementAndGet(b);
            total.increment();
        }

        void reset() {
            for (int i = 0; i < BUCKETS; i++) counts.set(i, 0);
            total.reset();
        }

        long count() {
            return total.sum();
        }

        /** The q-quantile in milliseconds (q = 0.5 for the median). */
        double quantileMs(double q) {
            long n = total.sum();
            if (n == 0) return Double.NaN;
            long target = (long) Math.ceil(q * n);
            long seen = 0;
            for (int i = 0; i < BUCKETS; i++) {
                seen += counts.get(i);
                if (seen >= target) return (i + 0.5) / 10.0;
            }
            return BUCKETS / 10.0;
        }
    }
}
