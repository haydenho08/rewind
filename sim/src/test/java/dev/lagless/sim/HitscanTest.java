package dev.lagless.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.sim.Hitscan.Target;
import java.util.List;
import org.junit.jupiter.api.Test;

class HitscanTest {
    private static final double R = SimConfig.PLAYER_RADIUS;

    @Test
    void rayHitsTheNearSideOfTheCircle() {
        // Shooting right along y=0 at a circle centred at (100, 0): enters at x = 100 - r.
        assertEquals(100 - R, Hitscan.rayCircle(0, 0, 1, 0, 100, 0, R), 1e-9);
    }

    @Test
    void grazingAndMissing() {
        // Offset by exactly r: a tangent touch counts as a hit.
        assertEquals(100, Hitscan.rayCircle(0, 0, 1, 0, 100, R, R), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, Hitscan.rayCircle(0, 0, 1, 0, 100, R + 0.01, R));
    }

    @Test
    void targetsBehindTheShooterAreNotHit() {
        assertEquals(Double.POSITIVE_INFINITY, Hitscan.rayCircle(0, 0, 1, 0, -100, 0, R));
    }

    @Test
    void shooterInsideTheCircleHitsAtZero() {
        assertEquals(0, Hitscan.rayCircle(0, 0, 1, 0, 5, 5, R));
    }

    @Test
    void traceReturnsTheNearestTargetAndSkipsTheShooter() {
        List<Target> targets = List.of(new Target(1, 0, 0), new Target(2, 300, 0), new Target(3, 200, 0));
        Hitscan.Hit hit = Hitscan.trace(0, 0, 0, SimConfig.SHOT_RANGE, 1, targets);
        assertNotNull(hit);
        assertEquals(3, hit.targetId(), "the closer of the two players in the line of fire");
    }

    @Test
    void traceRespectsRangeAndAngle() {
        List<Target> targets = List.of(new Target(2, 0, 500));
        assertNotNull(Hitscan.trace(0, 0, Math.PI / 2, 1000, 1, targets), "+y is down: aim pi/2 points at it");
        assertNull(Hitscan.trace(0, 0, -Math.PI / 2, 1000, 1, targets), "aiming up misses");
        assertNull(Hitscan.trace(0, 0, Math.PI / 2, 400, 1, targets), "out of range");
    }

    @Test
    void aSmallAimErrorMissesAtLongRange() {
        // At 500 units a 16-unit hitbox spans about +-1.8 degrees: aiming matters.
        List<Target> targets = List.of(new Target(2, 500, 0));
        assertNotNull(Hitscan.trace(0, 0, Math.toRadians(1.5), 1000, 1, targets));
        assertNull(Hitscan.trace(0, 0, Math.toRadians(2.5), 1000, 1, targets));
        assertTrue(Math.toDegrees(Math.asin(R / 500)) < 2);
    }
}
