package dev.lagless.server.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.sim.InputCmd;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class InputBufferTest {
    private static InputCmd cmd(int seq) {
        return new InputCmd(seq, 0);
    }

    private static List<Integer> seqs(List<InputCmd> cmds) {
        return cmds.stream().map(InputCmd::seq).toList();
    }

    @Test
    void consumesOneInputPerTick() {
        InputBuffer b = new InputBuffer();
        b.offer(cmd(1), 0);
        b.offer(cmd(2), 0);
        assertEquals(List.of(1), seqs(b.takeForTick()));
        assertEquals(List.of(2), seqs(b.takeForTick()));
    }

    @Test
    void emptyTickIsAStarveNotALoss() {
        InputBuffer b = new InputBuffer();
        assertEquals(List.of(), b.takeForTick());
        assertEquals(1, b.starvedTicks());
        b.offer(cmd(1), 0);
        assertEquals(List.of(1), seqs(b.takeForTick())); // applied late, not dropped
    }

    @Test
    void catchesUpWhenTooManyAreQueued() {
        InputBuffer b = new InputBuffer();
        for (int s = 1; s <= 6; s++) b.offer(cmd(s), 0);
        assertEquals(List.of(1, 2), seqs(b.takeForTick())); // 5 left > target: take two
        assertEquals(List.of(3, 4), seqs(b.takeForTick())); // 3 left > target: take two
        assertEquals(List.of(5), seqs(b.takeForTick()));    // 1 left: back to one per tick
    }

    @Test
    void rejectsDuplicatesAndAlreadyAppliedInputs() {
        InputBuffer b = new InputBuffer();
        assertTrue(b.offer(cmd(5), 0));
        assertFalse(b.offer(cmd(5), 0), "duplicate while queued");
        assertFalse(b.offer(cmd(3), 4), "older than the last applied input");
    }

    @Test
    void reorderedArrivalIsPutBackInOrder() {
        InputBuffer b = new InputBuffer();
        b.offer(cmd(1), 0);
        b.offer(cmd(3), 0);
        assertTrue(b.offer(cmd(2), 0)); // arrived after 3, but 1 hasn't been consumed yet
        List<Integer> order = new ArrayList<>();
        b.iteratorForTest().forEachRemaining(c -> order.add(c.seq()));
        assertEquals(List.of(1, 2, 3), order);
    }

    @Test
    void isBounded() {
        InputBuffer b = new InputBuffer();
        for (int s = 1; s <= 100; s++) b.offer(cmd(s), 0);
        assertEquals(InputBuffer.MAX_QUEUED, b.depth());
    }

    /**
     * The point of the buffer, as a number. Inputs are sent every tick but arrive with
     * jitter: some ticks get none, some get two. Without a buffer the player's movement per
     * tick follows the jitter. With it, after settling, the player moves exactly once per tick.
     */
    @Test
    void turnsJitteryArrivalsIntoSteadyMovement() {
        // Arrivals per tick: a pattern with empty ticks and double ticks (same total as ticks).
        int[] arrivals = {1, 0, 2, 1, 1, 0, 2, 1, 0, 1, 2, 1, 1, 1, 0, 2};
        InputBuffer b = new InputBuffer();
        int seq = 0;
        int unevenTicks = 0;
        for (int round = 0; round < 50; round++) {
            for (int a : arrivals) {
                for (int i = 0; i < a; i++) b.offer(cmd(++seq), 0);
                int applied = b.takeForTick().size();
                if (round > 0 && applied != 1) unevenTicks++; // ignore the settling round
            }
        }
        assertEquals(0, unevenTicks);
        assertTrue(b.depth() <= InputBuffer.TARGET_DEPTH, "latency stays bounded, depth=" + b.depth());
    }
}
