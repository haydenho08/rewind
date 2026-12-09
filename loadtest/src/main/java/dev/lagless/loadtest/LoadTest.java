package dev.lagless.loadtest;

import dev.lagless.sim.SimConfig;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Load test: N headless bots against a running server, then one summary of what it cost.
 *
 * <pre>
 *   .\gradlew.bat :loadtest:run --args="--bots 128 --rooms 1 --shoot"
 *
 *   --url ws://localhost:8080/ws   server to test
 *   --bots N                       how many players (default 32)
 *   --rooms R                      spread bots over rooms 1..R (bot i -> room i % R + 1);
 *                                  0 = let the server choose (default 1)
 *   --shoot                        bots also fire at the nearest player (5 shots/s max)
 *   --no-ack                       never ack snapshots, so the server must send full ones
 *   --warmup S / --seconds S       settle time, then measurement time (default 5 / 20)
 * </pre>
 *
 * Measured on the client side: bandwidth per bot, snapshot rate and size, and input-to-ack
 * latency (command sent until a snapshot shows it applied). Reported by the server per room:
 * tick time, tick rate and process CPU. The server must allow the room size
 * (LAGLESS_ROOM_CAPACITY) and the bots run on the same machine unless --url says otherwise,
 * so their CPU competes with the server's: the server's own CPU figure excludes the bots.
 */
public final class LoadTest {
    private LoadTest() {}

    public static void main(String[] args) throws Exception {
        URI url = URI.create("ws://localhost:8080/ws");
        int bots = 32;
        int rooms = 1;
        boolean shoot = false;
        boolean ack = true;
        int warmup = 5;
        int seconds = 20;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--url" -> url = URI.create(args[++i]);
                case "--bots" -> bots = Integer.parseInt(args[++i]);
                case "--rooms" -> rooms = Integer.parseInt(args[++i]);
                case "--shoot" -> shoot = true;
                case "--no-ack" -> ack = false;
                case "--warmup" -> warmup = Integer.parseInt(args[++i]);
                case "--seconds" -> seconds = Integer.parseInt(args[++i]);
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }

        Metrics metrics = new Metrics();
        HttpClient http = HttpClient.newHttpClient();
        List<Bot> all = new ArrayList<>();
        List<CompletableFuture<?>> connecting = new ArrayList<>();
        for (int i = 0; i < bots; i++) {
            Bot b = new Bot(i, rooms == 0 ? 0 : i % rooms + 1, shoot, ack, metrics);
            all.add(b);
            connecting.add(b.connect(http, url));
            if (i % 16 == 15) Thread.sleep(20); // don't SYN-flood our own server
        }
        CompletableFuture.allOf(connecting.toArray(new CompletableFuture<?>[0])).get(30, TimeUnit.SECONDS);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (metrics.joinedCount.sum() < bots && System.nanoTime() < deadline) Thread.sleep(50);
        System.out.printf("%d/%d bots joined%n", metrics.joinedCount.sum(), bots);

        // The sender: one thread for all bots, on a fixed 30 Hz schedule (absolute deadlines,
        // so it doesn't drift slower than the server's tick rate).
        Thread sender = new Thread(() -> {
            long next = System.nanoTime();
            long period = 1_000_000_000L / SimConfig.TICK_RATE;
            while (!Thread.currentThread().isInterrupted()) {
                for (Bot b : all) b.tick();
                next += period;
                long wait;
                while ((wait = next - System.nanoTime()) > 0) LockSupport.parkNanos(wait);
            }
        }, "bot-sender");
        sender.setDaemon(true);
        sender.start();

        Thread.sleep(warmup * 1000L);
        metrics.reset();
        long t0 = System.nanoTime();
        Thread.sleep(seconds * 1000L);
        double elapsed = (System.nanoTime() - t0) / 1e9;
        metrics.stop();
        sender.interrupt();
        report(metrics, bots, rooms, shoot, ack, elapsed);
        for (Bot b : all) b.close();
        Thread.sleep(500);
        System.exit(0);
    }

    private static void report(Metrics m, int bots, int rooms, boolean shoot, boolean ack, double secs) {
        double inPerBot = m.bytesIn.sum() / secs / bots;
        double outPerBot = m.bytesOut.sum() / secs / bots;
        double snapsPerBot = m.snapshots.sum() / secs / bots;
        double avgSnapshot = m.snapshots.sum() == 0 ? 0 : m.snapshotBytes.sum() / (double) m.snapshots.sum();
        double fullPct = m.snapshots.sum() == 0 ? 0 : 100.0 * m.fullSnapshots.sum() / m.snapshots.sum();

        double tickAvg = 0, tickMax = 0, rateMin = Double.MAX_VALUE, cpu = 0, roomOut = 0;
        int n = 0;
        for (Metrics.RoomStats r : m.rooms.values()) {
            synchronized (r) {
                if (r.samples == 0) continue;
                tickAvg += r.tickMsAvgSum / r.samples;
                tickMax = Math.max(tickMax, r.tickMsMax);
                rateMin = Math.min(rateMin, r.tickRateMin);
                cpu += r.cpuSum / r.samples; // the same process figure, averaged per room below
                roomOut += r.bytesOutSum / r.samples;
                n++;
            }
        }
        if (n > 0) {
            tickAvg /= n;
            cpu /= n;
        }

        Locale L = Locale.ROOT;
        System.out.println();
        System.out.printf(L, "== %d bots in %s rooms, %s, %s, %.1f s ==%n", bots, rooms == 0 ? "auto" : rooms,
                shoot ? "shooting" : "walking", ack ? "delta snapshots" : "FULL snapshots (--no-ack)", secs);
        System.out.printf(L, "per bot     : in %.2f KB/s, out %.2f KB/s, %.1f snapshots/s%n", inPerBot / 1024, outPerBot / 1024, snapsPerBot);
        System.out.printf(L, "snapshots   : avg %.0f B, %.2f%% full, %d undecodable%n", avgSnapshot, fullPct, m.undecodable.sum());
        System.out.printf(L, "input->ack  : p50 %.1f ms, p99 %.1f ms, max-bucket p99.9 %.1f ms (%d samples)%n",
                m.ackLatency.quantileMs(0.5), m.ackLatency.quantileMs(0.99), m.ackLatency.quantileMs(0.999), m.ackLatency.count());
        System.out.printf(L, "server      : tick avg %.2f ms (mean of rooms), max %.2f ms, min rate %.1f/s, CPU %.1f%% of all cores, out %.1f KB/s total%n",
                tickAvg, tickMax, n == 0 ? 0 : rateMin, cpu, roomOut / 1024);
        System.out.printf(L, "health      : %d disconnects, %d errors, %d sends skipped%n", m.disconnects.sum(), m.errors.sum(), m.sendsSkipped.sum());
        // One machine-readable line for collecting results.
        System.out.printf(L, "RESULT,%d,%d,%b,%b,%.0f,%.0f,%.1f,%.0f,%.2f,%.1f,%.1f,%.2f,%.2f,%.1f,%.1f,%d%n",
                bots, rooms, shoot, ack, inPerBot, outPerBot, snapsPerBot, avgSnapshot, fullPct,
                m.ackLatency.quantileMs(0.5), m.ackLatency.quantileMs(0.99), tickAvg, tickMax, n == 0 ? 0 : rateMin, cpu, m.disconnects.sum());
    }
}
