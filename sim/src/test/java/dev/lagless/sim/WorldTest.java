package dev.lagless.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class WorldTest {
    private static final double STEP = SimConfig.PLAYER_SPEED * SimConfig.DT;

    @Test
    void playersJoinAtDeterministicSpawnAndLeave() {
        World w = new World();
        PlayerState a = w.addPlayer(1, "a");
        PlayerState again = new World().addPlayer(1, "a");
        assertEquals(a.x(), again.x());
        assertEquals(a.y(), again.y());

        w.addPlayer(2, "b");
        assertEquals(2, w.players().size());
        assertTrue(w.removePlayer(1));
        assertFalse(w.removePlayer(1));
        assertNull(w.player(1));
        assertEquals(1, w.players().size());
    }

    @Test
    void duplicatePlayerIdIsRejected() {
        World w = new World();
        w.addPlayer(1, "a");
        assertThrows(IllegalStateException.class, () -> w.addPlayer(1, "again"));
    }

    @Test
    void inputMovesPlayerAndRecordsSeq() {
        World w = new World();
        PlayerState p = w.addPlayer(1, "a");
        double x0 = p.x();
        assertEquals(World.InputResult.APPLIED, w.applyInput(1, new InputCmd(1, Keys.RIGHT)));
        assertEquals(x0 + STEP, p.x(), 1e-9);
        assertEquals(1, p.lastProcessedSeq());
    }

    @Test
    void duplicateAndStaleInputsAreIgnored() {
        World w = new World();
        PlayerState p = w.addPlayer(1, "a");
        w.applyInput(1, new InputCmd(5, Keys.RIGHT));
        double x = p.x();

        assertEquals(World.InputResult.IGNORED, w.applyInput(1, new InputCmd(5, Keys.RIGHT)), "duplicate");
        assertEquals(World.InputResult.IGNORED, w.applyInput(1, new InputCmd(3, Keys.RIGHT)), "stale / reordered");
        assertEquals(x, p.x());
        assertEquals(5, p.lastProcessedSeq());

        // Gaps are fine: a lost input is simply never applied.
        assertEquals(World.InputResult.APPLIED, w.applyInput(1, new InputCmd(7, Keys.RIGHT)));
        assertEquals(7, p.lastProcessedSeq());
    }

    @Test
    void inputForUnknownPlayerIsIgnored() {
        assertEquals(World.InputResult.IGNORED, new World().applyInput(42, new InputCmd(1, Keys.UP)));
    }

    @Test
    void invalidCommandsCannotBeConstructed() {
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(1, 1 << 5));
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(1, -1));
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(1, Keys.FIRE, 4.0, Double.NaN), "aim > pi");
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(1, Keys.FIRE, Double.NaN, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(1, Keys.FIRE, 0, -1), "negative view tick");
        assertThrows(IllegalArgumentException.class, () -> new InputCmd(1, Keys.FIRE, 0, Double.POSITIVE_INFINITY));
    }

    @Test
    void sameCommandsProduceSameWorld() {
        List<InputCmd> cmds = List.of(
                new InputCmd(1, Keys.UP), new InputCmd(2, Keys.UP | Keys.LEFT),
                new InputCmd(3, Keys.DOWN), new InputCmd(4, Keys.RIGHT));
        World a = new World();
        World b = new World();
        a.addPlayer(3, "p");
        b.addPlayer(3, "p");
        for (InputCmd c : cmds) {
            a.applyInput(3, c);
            b.applyInput(3, c);
            a.advanceTick();
            b.advanceTick();
        }
        assertEquals(a.player(3).x(), b.player(3).x());
        assertEquals(a.player(3).y(), b.player(3).y());
        assertEquals(4, a.tick());
    }

    @Test
    void playersIterateInIdOrder() {
        World w = new World();
        w.addPlayer(9, "c");
        w.addPlayer(2, "a");
        w.addPlayer(5, "b");
        assertEquals(List.of(2, 5, 9), w.players().stream().map(PlayerState::id).toList());
    }
}
