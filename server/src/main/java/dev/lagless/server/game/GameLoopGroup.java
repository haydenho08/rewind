package dev.lagless.server.game;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A fixed pool of game threads that tick rooms, like Netty's EventLoopGroup does for sockets.
 *
 * <p>Each room is pinned to ONE thread for its whole life, so the Stage 1 rule still holds per
 * room: exactly one thread ever touches a room's World, and the simulation needs no locks.
 * Rooms on different threads tick in parallel; rooms on the same thread tick one after the
 * other inside the same 33 ms frame.
 *
 * <p>Why not one thread per room? 100 rooms would mean 100 threads each waking 30 times a
 * second (context switches, and a spin-wait each). Why not a thread pool that runs any room
 * anywhere? Then a room could run on two threads at once, or hop threads every tick, and we'd
 * need locks or careful hand-offs. Pinning gives parallelism with no shared mutable state.
 */
public final class GameLoopGroup {
    private static final Logger log = LoggerFactory.getLogger(GameLoopGroup.class);
    /** If a thread falls this far behind (its rooms take longer than 33 ms), it skips ahead. */
    private static final int MAX_CATCH_UP_TICKS = 5;

    private final GameThread[] threads;

    public GameLoopGroup(int threadCount) {
        if (threadCount < 1) throw new IllegalArgumentException("need at least one game thread");
        threads = new GameThread[threadCount];
        for (int i = 0; i < threadCount; i++) threads[i] = new GameThread("game-" + i);
    }

    public int threadCount() {
        return threads.length;
    }

    /** Pins a room to a thread (round-robin by room id). Safe to call from any thread. */
    public void register(GameLoop room) {
        threads[(room.roomId() - 1) % threads.length].rooms.add(room);
    }

    public void start() {
        for (GameThread t : threads) t.thread.start();
    }

    public void stop() throws InterruptedException {
        for (GameThread t : threads) t.running = false;
        for (GameThread t : threads) t.thread.join(2000);
    }

    private static final class GameThread implements Runnable {
        /** Copy-on-write: rooms are added rarely (from Netty threads), iterated 30 times a second. */
        final List<GameLoop> rooms = new CopyOnWriteArrayList<>();
        final Thread thread;
        volatile boolean running = true;

        GameThread(String name) {
            thread = new Thread(this, name);
        }

        /**
         * Fixed-timestep loop ("Fix Your Timestep"): the simulation always advances in exact
         * 1/30 s steps, no matter how long a tick actually took. If a frame runs late, the next
         * one starts immediately to catch up, so game time keeps pace with wall-clock time.
         */
        @Override
        public void run() {
            long nextTick = System.nanoTime();
            while (running) {
                for (GameLoop room : rooms) room.runTick();
                long end = System.nanoTime();
                nextTick += GameLoop.TICK_NANOS;
                if (end - nextTick > MAX_CATCH_UP_TICKS * GameLoop.TICK_NANOS) {
                    log.warn("{} fell {} ms behind; skipping ahead", thread.getName(), (end - nextTick) / 1_000_000);
                    nextTick = end;
                }
                sleepUntil(nextTick);
            }
        }

        /**
         * Sleeps until {@code deadline}. OS sleeps are coarse (often 1-15 ms on Windows), so we
         * park until ~1.5 ms before the deadline, then spin briefly for precision. The spin
         * costs a little CPU per thread, one more reason not to have a thread per room.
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
    }
}
