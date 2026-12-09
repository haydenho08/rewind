package dev.lagless.server.game;

import dev.lagless.sim.InputCmd;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Per-player input jitter buffer: makes the server consume a player's inputs at a steady
 * one-per-tick pace, even though they arrive unevenly.
 *
 * <p>Why: a client sends one input every 33 ms, but timers and networks jitter. If the server
 * applied "whatever arrived this tick", a player would move 0 steps one tick and 2 the next
 * (measured: 9% of ticks were empty for a bot with no simulated lag). The authoritative
 * movement itself would stutter, and every other client would faithfully interpolate that
 * stutter. Buffering fixes it at the source.
 *
 * <p>Policy, per tick:
 * <ul>
 *   <li>Take one input if there is one. If none has arrived, the player doesn't move this tick
 *       (a "starve"). Nothing is lost: the input is applied when it arrives, so from then on
 *       one input stays queued, and that spare absorbs future jitter. The buffer settles at
 *       the depth the connection needs.
 *   <li>If more than {@link #TARGET_DEPTH} inputs are still waiting, take one more (catch up), so
 *       a burst of inputs can't add permanent latency.
 * </ul>
 * The cost: up to TARGET_DEPTH ticks of extra input delay. Prediction hides it on the player's
 * own screen; others see it as part of that player's latency.
 *
 * <p>Pure and single-threaded (owned by the game-loop thread).
 */
public final class InputBuffer {
    /** Inputs we tolerate queued before catching up (2 ticks = 67 ms of jitter absorbed). */
    static final int TARGET_DEPTH = 2;
    /** Hard cap; anything beyond is dropped. The rate limiter should make this unreachable. */
    static final int MAX_QUEUED = 16;

    private final ArrayDeque<InputCmd> queue = new ArrayDeque<>();
    /** Highest seq ever accepted into the queue. */
    private int highestSeq;
    private long starvedTicks;

    /**
     * Queues an input. Inputs arriving out of order are put back in order; duplicates and
     * inputs older than one already consumed are rejected.
     *
     * @return false if rejected as stale/duplicate or because the buffer is full
     */
    public boolean offer(InputCmd cmd, int lastAppliedSeq) {
        if (cmd.seq() <= lastAppliedSeq) return false;
        if (queue.size() >= MAX_QUEUED) return false;
        if (cmd.seq() > highestSeq) {
            queue.addLast(cmd);
            highestSeq = cmd.seq();
            return true;
        }
        // Late arrival but not yet consumed: insert in seq order (rare; reordering transports only).
        List<InputCmd> items = new ArrayList<>(queue);
        for (InputCmd q : items) if (q.seq() == cmd.seq()) return false;
        items.add(cmd);
        items.sort((a, b) -> Integer.compare(a.seq(), b.seq()));
        queue.clear();
        queue.addAll(items);
        return true;
    }

    /** The inputs to apply this tick: usually one, zero when starved, two when catching up. */
    public List<InputCmd> takeForTick() {
        if (queue.isEmpty()) {
            starvedTicks++;
            return List.of();
        }
        InputCmd first = queue.pollFirst();
        if (queue.size() > TARGET_DEPTH) return List.of(first, queue.pollFirst());
        return List.of(first);
    }

    public int depth() {
        return queue.size();
    }

    public long starvedTicks() {
        return starvedTicks;
    }

    Iterator<InputCmd> iteratorForTest() {
        return queue.iterator();
    }
}
