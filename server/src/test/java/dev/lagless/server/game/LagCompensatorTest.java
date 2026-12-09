package dev.lagless.server.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.server.protocol.SnapshotHistory;
import dev.lagless.server.protocol.SnapshotState;
import dev.lagless.sim.Hitscan.Target;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import dev.lagless.sim.SimConfig;
import dev.lagless.sim.World;
import java.util.List;
import org.junit.jupiter.api.Test;

class LagCompensatorTest {
    private static final double STEP = SimConfig.PLAYER_SPEED * SimConfig.DT;

    /** A world where player 1 walks right one step per tick; every tick is recorded. */
    private final World world = new World();
    private final SnapshotHistory history = new SnapshotHistory();
    private final LagCompensator lc = new LagCompensator(history);
    private int seq;

    private void runTicks(int n) {
        for (int i = 0; i < n; i++) {
            world.applyInput(1, new InputCmd(++seq, Keys.RIGHT));
            world.advanceTick();
            history.record(SnapshotState.capture(world));
        }
    }

    private Target only(List<Target> targets, int id) {
        return targets.stream().filter(t -> t.id() == id).findFirst().orElseThrow();
    }

    @Test
    void rewindsToARecordedTickExactly() {
        world.addPlayer(1, "walker");
        double x0 = world.player(1).x();
        runTicks(10);
        assertEquals(x0 + 4 * STEP, only(lc.targetsAt(4), 1).x(), 1e-9);
        assertEquals(x0 + 10 * STEP, only(lc.targetsAt(10), 1).x(), 1e-9);
    }

    @Test
    void blendsBetweenTicksLikeTheClientInterpolator() {
        world.addPlayer(1, "walker");
        double x0 = world.player(1).x();
        runTicks(10);
        // The client drew the walker at render tick 6.25: a quarter of the way from tick 6 to 7.
        assertEquals(x0 + 6.25 * STEP, only(lc.targetsAt(6.25), 1).x(), 1e-9);
    }

    @Test
    void viewTicksAreClampedToTheRewindWindow() {
        long latest = 100;
        assertEquals(latest - LagCompensator.MAX_REWIND_TICKS, LagCompensator.clampViewTick(3, latest), "too old");
        assertEquals(latest, LagCompensator.clampViewTick(250.5, latest), "claims to see the future");
        assertEquals(97.5, LagCompensator.clampViewTick(97.5, latest));
    }

    @Test
    void historyIsBoundedAndForgetsOldTicks() {
        world.addPlayer(1, "walker");
        runTicks(SnapshotHistory.CAPACITY + 10);
        assertNull(lc.targetsAt(5), "overwritten in the ring buffer");
        assertTrue(SnapshotHistory.CAPACITY > LagCompensator.MAX_REWIND_TICKS + 1,
                "every tick inside the rewind window (and the one after it) must still be stored");
    }

    @Test
    void playersWhoWereDownOrNotYetJoinedCantBeHit() {
        world.addPlayer(1, "walker");
        world.addPlayer(2, "victim");
        runTicks(3); // ticks 1-3: both alive
        for (int i = 0; i < 4; i++) world.applyHit(1, 2);
        runTicks(3); // ticks 4-6: victim down
        world.addPlayer(3, "late joiner");
        runTicks(3); // ticks 7-9

        assertEquals(List.of(1, 2), lc.targetsAt(2).stream().map(Target::id).toList());
        assertEquals(List.of(1), lc.targetsAt(5).stream().map(Target::id).toList(), "victim was down");
        assertEquals(List.of(1, 3), lc.targetsAt(8).stream().map(Target::id).toList());
    }
}
