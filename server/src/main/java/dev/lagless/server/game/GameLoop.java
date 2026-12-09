package dev.lagless.server.game;

import dev.lagless.server.net.Session;
import dev.lagless.server.protocol.ServerMessages;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.SimConfig;
import dev.lagless.sim.World;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The authoritative game loop. Runs on ONE dedicated thread and owns all game state.
 *
 * <p>Threading model:
 * <ul>
 *   <li>Netty event-loop threads parse/validate messages and call {@link #submit}, which only
 *       appends to a lock-free {@link ConcurrentLinkedQueue}. They never touch the World.
 *   <li>This thread, at the start of every tick, drains that queue, applies the events, steps
 *       the World, then hands encoded snapshots back to Netty via {@link Session#send}, which
 *       never blocks.
 * </ul>
 * Because only this thread reads or writes the World, the simulation needs no locks at all.
 */
public final class GameLoop implements Runnable {
    private static final Logger log = LoggerFactory.getLogger(GameLoop.class);

    public static final long TICK_NANOS = 1_000_000_000L / SimConfig.TICK_RATE;
    public static final int MAX_PLAYERS = 32;
    /** If we fall this many ticks behind (GC pause, laptop sleep), give up catching up. */
    private static final int MAX_CATCH_UP_TICKS = 5;

    private final Queue<GameEvent> inbox = new ConcurrentLinkedQueue<>();
    private final ServerMetrics metrics;

    // ---- Everything below is owned by the game-loop thread only. ----
    private final World world = new World();
    private final Map<Session, Integer> playerBySession = new HashMap<>();
    /** One jitter buffer per player id (TreeMap: apply inputs in deterministic player order). */
    private final Map<Integer, InputBuffer> inputBuffers = new TreeMap<>();
    private int nextPlayerId = 1;

    private long statsWindowStart;
    private int ticksInWindow;
    private long tickNanosSum;
    private long tickNanosMax;

    private volatile boolean running = true;

    public GameLoop(ServerMetrics metrics) {
        this.metrics = metrics;
    }

    /** Called from Netty threads. Lock-free and non-blocking. */
    public void submit(GameEvent event) {
        inbox.add(event);
    }

    public void stop() {
        running = false;
    }

    /**
     * Fixed-timestep loop ("Fix Your Timestep"): the simulation always advances in exact
     * 1/30 s steps, no matter how long a tick actually took. If a tick runs late, the next
     * one starts immediately to catch up, so game time keeps pace with wall-clock time.
     */
    @Override
    public void run() {
        long nextTick = System.nanoTime();
        statsWindowStart = nextTick;
        while (running) {
            long start = System.nanoTime();
            tick();
            long end = System.nanoTime();
            recordTickTime(end - start, end);

            nextTick += TICK_NANOS;
            if (end - nextTick > MAX_CATCH_UP_TICKS * TICK_NANOS) {
                log.warn("Game loop fell {} ms behind; skipping ahead", (end - nextTick) / 1_000_000);
                nextTick = end;
            }
            sleepUntil(nextTick);
        }
        log.info("Game loop stopped");
    }

    /** One simulation step. Package-private so tests can drive the loop without a thread. */
    void tick() {
        drainInbox();
        applyBufferedInputs();
        world.advanceTick();
        broadcastSnapshot();
    }

    /** Each player consumes ~one input per tick from their jitter buffer (see InputBuffer). */
    private void applyBufferedInputs() {
        for (Map.Entry<Integer, InputBuffer> e : inputBuffers.entrySet()) {
            for (InputCmd cmd : e.getValue().takeForTick()) {
                if (!world.applyInput(e.getKey(), cmd)) metrics.inputsStale.increment();
            }
        }
    }

    private void drainInbox() {
        GameEvent e;
        while ((e = inbox.poll()) != null) {
            switch (e) {
                case GameEvent.Join j -> handleJoin(j);
                case GameEvent.Input in -> handleInput(in);
                case GameEvent.Leave l -> handleLeave(l);
            }
        }
    }

    private void handleJoin(GameEvent.Join j) {
        if (playerBySession.containsKey(j.session())) return; // already joined
        if (playerBySession.size() >= MAX_PLAYERS) {
            j.session().send(ServerMessages.error("server full"), false);
            j.session().close();
            return;
        }
        int id = nextPlayerId++;
        world.addPlayer(id, j.name());
        playerBySession.put(j.session(), id);
        inputBuffers.put(id, new InputBuffer());
        j.session().send(ServerMessages.welcome(id), false);
        log.info("Player {} '{}' joined from {} ({} online)", id, j.name(), j.session(), playerBySession.size());
    }

    private void handleInput(GameEvent.Input in) {
        Integer id = playerBySession.get(in.session());
        if (id == null) return; // input before join, or after leave: ignore
        // Stage 3: queue it; applyBufferedInputs() consumes it at a steady pace.
        int lastApplied = world.player(id).lastProcessedSeq();
        if (!inputBuffers.get(id).offer(in.cmd(), lastApplied)) metrics.inputsStale.increment();
    }

    private void handleLeave(GameEvent.Leave l) {
        Integer id = playerBySession.remove(l.session());
        if (id != null) {
            world.removePlayer(id);
            inputBuffers.remove(id);
            log.info("Player {} left ({} online)", id, playerBySession.size());
        }
    }

    private void broadcastSnapshot() {
        if (playerBySession.isEmpty()) return;
        byte[] snapshot = ServerMessages.snapshot(world); // encoded once, shared by everyone
        for (Session s : playerBySession.keySet()) {
            if (!s.send(snapshot, true)) metrics.snapshotsDropped.increment();
        }
    }

    private void recordTickTime(long tickNanos, long now) {
        ticksInWindow++;
        tickNanosSum += tickNanos;
        tickNanosMax = Math.max(tickNanosMax, tickNanos);
        long windowNanos = now - statsWindowStart;
        if (windowNanos >= 1_000_000_000L) {
            if (!playerBySession.isEmpty()) {
                double tickRate = ticksInWindow * 1e9 / windowNanos;
                byte[] stats = ServerMessages.stats(tickRate, tickNanosSum / 1e6 / ticksInWindow,
                        tickNanosMax / 1e6, playerBySession.size(),
                        metrics.inputsRateLimited.sum(), metrics.inputsStale.sum());
                for (Session s : playerBySession.keySet()) s.send(stats, true);
            }
            statsWindowStart = now;
            ticksInWindow = 0;
            tickNanosSum = 0;
            tickNanosMax = 0;
        }
    }

    /**
     * Sleeps until {@code deadline}. OS sleeps are coarse (often 1-15 ms on Windows), so we
     * park until ~1.5 ms before the deadline, then spin briefly for precision. The spin costs
     * a little CPU but keeps ticks evenly spaced.
     */
    private static void sleepUntil(long deadline) {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            if (remaining > 2_000_000) {
                LockSupport.parkNanos(remaining - 1_500_000);
            } else {
                Thread.onSpinWait();
            }
        }
    }

    // ---- Test hooks (read on the game thread / in single-threaded tests only) ----
    World worldForTest() {
        return world;
    }
}
