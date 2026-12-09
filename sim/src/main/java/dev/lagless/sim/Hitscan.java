package dev.lagless.sim;

/**
 * Hitscan ("instant bullet") geometry: a ray from the shooter against circular hitboxes.
 *
 * <p>Hitscan weapons are where lag compensation matters most, because the shot resolves the
 * instant it is fired: the only question is WHERE the targets were at that instant. (A slow
 * projectile would instead be simulated tick by tick on the server.)
 *
 * <p>Pure math, no game state: the server decides which target positions to test against
 * (present positions, or positions rewound by lag compensation).
 */
public final class Hitscan {
    private Hitscan() {}

    /** A candidate hitbox: a circle of {@link SimConfig#PLAYER_RADIUS} at (x, y). */
    public record Target(int id, double x, double y) {}

    /** The first target the ray touched, and how far along the ray it was. */
    public record Hit(int targetId, double distance) {}

    /**
     * Distance along the ray (origin o, unit direction d) to the first point inside the circle
     * (c, r), or {@code Double.POSITIVE_INFINITY} if the ray misses. A shooter standing inside
     * the circle hits it at distance 0.
     *
     * <p>Derivation: points on the ray are o + t*d. Solve |o + t*d - c|^2 = r^2 for t, which is
     * the quadratic t^2 + 2(f.d)t + (f.f - r^2) = 0 with f = o - c (d is unit length, so a = 1).
     */
    public static double rayCircle(double ox, double oy, double dx, double dy, double cx, double cy, double r) {
        double fx = ox - cx;
        double fy = oy - cy;
        double c = fx * fx + fy * fy - r * r;
        if (c <= 0) return 0; // origin already inside the circle
        double b = fx * dx + fy * dy;
        if (b > 0) return Double.POSITIVE_INFINITY; // circle is behind us
        double disc = b * b - c;
        if (disc < 0) return Double.POSITIVE_INFINITY; // ray passes beside it
        return -b - Math.sqrt(disc);
    }

    /**
     * Fires a ray at angle {@code aim} and returns the nearest target hit within {@code range},
     * or null. The shooter itself is skipped. Ties go to the target listed first, so with
     * targets in id order the result is deterministic.
     */
    public static Hit trace(double ox, double oy, double aim, double range, int shooterId, Iterable<Target> targets) {
        double dx = Math.cos(aim);
        double dy = Math.sin(aim);
        Hit best = null;
        for (Target t : targets) {
            if (t.id() == shooterId) continue;
            double dist = rayCircle(ox, oy, dx, dy, t.x(), t.y(), SimConfig.PLAYER_RADIUS);
            if (dist <= range && (best == null || dist < best.distance())) best = new Hit(t.id(), dist);
        }
        return best;
    }
}
