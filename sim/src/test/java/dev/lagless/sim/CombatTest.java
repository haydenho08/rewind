package dev.lagless.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.sim.World.InputResult;
import org.junit.jupiter.api.Test;

/** Health, fire rate, elimination, scoring and respawn: the rules in World/PlayerState. */
class CombatTest {
    private static InputCmd fire(int seq) {
        return new InputCmd(seq, Keys.FIRE, 0, Double.NaN);
    }

    @Test
    void holdingFireShootsOncePerCooldown() {
        World w = new World();
        w.addPlayer(1, "a");
        int shots = 0;
        for (int seq = 1; seq <= 30; seq++) if (w.applyInput(1, fire(seq)) == InputResult.FIRED) shots++;
        // 30 commands = 1 s of holding the trigger: 5 shots/s.
        assertEquals(30 / SimConfig.FIRE_COOLDOWN_CMDS, shots);
    }

    @Test
    void cooldownCountsCommandsNotSeqNumbers() {
        // A cheater skipping seq numbers (1, 100, 200, ...) still waits 6 commands per shot.
        World w = new World();
        w.addPlayer(1, "a");
        assertEquals(InputResult.FIRED, w.applyInput(1, fire(1)));
        assertEquals(InputResult.APPLIED, w.applyInput(1, fire(100)));
        assertEquals(InputResult.APPLIED, w.applyInput(1, fire(200)));
    }

    @Test
    void fourHitsEliminateAndCreditTheShooter() {
        World w = new World();
        w.addPlayer(1, "shooter");
        PlayerState v = w.addPlayer(2, "victim");
        for (int i = 0; i < 3; i++) assertFalse(w.applyHit(1, 2));
        assertEquals(SimConfig.MAX_HEALTH - 3 * SimConfig.SHOT_DAMAGE, v.health());
        assertTrue(w.applyHit(1, 2), "fourth hit is the elimination");
        assertFalse(v.alive());
        assertEquals(1, w.player(1).kills());
        assertEquals(1, v.deaths());
        assertFalse(w.applyHit(1, 2), "can't hit someone who is already down");
        assertEquals(1, w.player(1).kills());
    }

    @Test
    void deadPlayersDontMoveOrShootButTheirInputsAreStillAcknowledged() {
        World w = new World();
        w.addPlayer(1, "a");
        PlayerState v = w.addPlayer(2, "b");
        for (int i = 0; i < 4; i++) w.applyHit(1, 2);
        double x = v.x();
        assertEquals(InputResult.APPLIED, w.applyInput(2, new InputCmd(1, Keys.RIGHT | Keys.FIRE, 0, Double.NaN)));
        assertEquals(x, v.x());
        assertEquals(1, v.lastProcessedSeq(), "acked, so the client's reconciliation keeps working");
    }

    @Test
    void respawnAfterTwoSecondsWithFullHealthSomewhereElse() {
        World w = new World();
        w.addPlayer(1, "a");
        PlayerState v = w.addPlayer(2, "b");
        double x0 = v.x();
        double y0 = v.y();
        for (int i = 0; i < 4; i++) w.applyHit(1, 2);

        for (int t = 1; t < SimConfig.RESPAWN_TICKS; t++) {
            w.advanceTick();
            assertFalse(v.alive(), "still down at tick " + t);
        }
        w.advanceTick();
        assertTrue(v.alive());
        assertEquals(SimConfig.MAX_HEALTH, v.health());
        assertTrue(v.x() != x0 || v.y() != y0, "respawns at the next spawn point, not where they started");
        // And can fire straight away.
        assertEquals(InputResult.FIRED, w.applyInput(2, fire(1)));
    }
}
