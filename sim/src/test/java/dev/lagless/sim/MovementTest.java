package dev.lagless.sim;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MovementTest {
    private static final double EPS = 1e-9;
    private static final double STEP = SimConfig.PLAYER_SPEED * SimConfig.DT;

    @Test
    void noKeysMeansNoMovement() {
        assertArrayEquals(new double[] {500, 400}, Movement.step(500, 400, 0, SimConfig.DT), EPS);
    }

    @Test
    void eachDirectionMovesOneStep() {
        assertArrayEquals(new double[] {500, 400 - STEP}, Movement.step(500, 400, Keys.UP, SimConfig.DT), EPS);
        assertArrayEquals(new double[] {500, 400 + STEP}, Movement.step(500, 400, Keys.DOWN, SimConfig.DT), EPS);
        assertArrayEquals(new double[] {500 - STEP, 400}, Movement.step(500, 400, Keys.LEFT, SimConfig.DT), EPS);
        assertArrayEquals(new double[] {500 + STEP, 400}, Movement.step(500, 400, Keys.RIGHT, SimConfig.DT), EPS);
    }

    @Test
    void oppositeKeysCancel() {
        assertArrayEquals(new double[] {500, 400},
                Movement.step(500, 400, Keys.LEFT | Keys.RIGHT | Keys.UP | Keys.DOWN, SimConfig.DT), EPS);
    }

    @Test
    void diagonalIsNotFasterThanStraight() {
        double[] p = Movement.step(500, 400, Keys.UP | Keys.RIGHT, SimConfig.DT);
        double dist = Math.hypot(p[0] - 500, p[1] - 400);
        // Each axis is snapped to 1/32 unit, so the length can be off by at most half a
        // quantum per axis: about 0.02 units, not the 41% a missing 1/sqrt(2) would add.
        assertEquals(STEP, dist, Math.sqrt(2) / (2.0 * SimConfig.POSITION_SCALE));
    }

    @Test
    void positionIsClampedInsideArena() {
        double r = SimConfig.PLAYER_RADIUS;
        assertArrayEquals(new double[] {r, r}, Movement.step(r, r, Keys.UP | Keys.LEFT, SimConfig.DT), EPS);
        double maxX = SimConfig.ARENA_WIDTH - r;
        double maxY = SimConfig.ARENA_HEIGHT - r;
        assertArrayEquals(new double[] {maxX, maxY},
                Movement.step(maxX - 1, maxY - 1, Keys.DOWN | Keys.RIGHT, SimConfig.DT), EPS);
    }

    @Test
    void positionsAreAlwaysMultiplesOfTheWirePrecision() {
        double x = 300.1;
        double y = 300.7;
        int[] pattern = {Keys.UP | Keys.RIGHT, Keys.RIGHT, Keys.DOWN | Keys.LEFT, 0};
        for (int i = 0; i < 200; i++) {
            double[] p = Movement.step(x, y, pattern[i % pattern.length], SimConfig.DT);
            x = p[0];
            y = p[1];
            double sx = x * SimConfig.POSITION_SCALE;
            double sy = y * SimConfig.POSITION_SCALE;
            assertEquals(Math.rint(sx), sx, "x = " + x + " is not a multiple of 1/32");
            assertEquals(Math.rint(sy), sy);
        }
    }

    @Test
    void isExactlyDeterministic() {
        // Same inputs must give bit-identical outputs; prediction in Stage 2 depends on it.
        double x1 = 300, y1 = 300, x2 = 300, y2 = 300;
        int[] pattern = {Keys.UP, Keys.UP | Keys.RIGHT, Keys.RIGHT, 0, Keys.DOWN | Keys.LEFT};
        for (int i = 0; i < 1000; i++) {
            int keys = pattern[i % pattern.length];
            double[] a = Movement.step(x1, y1, keys, SimConfig.DT);
            double[] b = Movement.step(x2, y2, keys, SimConfig.DT);
            x1 = a[0]; y1 = a[1]; x2 = b[0]; y2 = b[1];
        }
        assertEquals(Double.doubleToRawLongBits(x1), Double.doubleToRawLongBits(x2));
        assertEquals(Double.doubleToRawLongBits(y1), Double.doubleToRawLongBits(y2));
    }
}
