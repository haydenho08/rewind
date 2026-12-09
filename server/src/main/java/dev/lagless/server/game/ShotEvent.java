package dev.lagless.server.game;

/**
 * One resolved shot, broadcast in the next snapshot so every client can draw the tracer and
 * the shooter can see how the server judged it.
 *
 * @param tick       the tick in which the shot was resolved
 * @param shooter    shooter's player id
 * @param seq        the shooter's input seq that fired it (lets the shooter match it up)
 * @param x1         ray origin (the shooter's present position)
 * @param x2         where the tracer ends: the hit point, or full range on a miss
 * @param victim     id of the player hit, or 0 for a miss
 * @param kill       whether the hit eliminated the victim
 * @param rewindMs   how far back the targets were rewound, relative to the newest snapshot
 *                   (NaN: not lag-compensated)
 * @param hx         victim's position as rewound (what the shooter saw)
 * @param nx         victim's position right now on the server
 */
public record ShotEvent(
        long tick, int shooter, int seq,
        double x1, double y1, double x2, double y2,
        int victim, boolean kill, double rewindMs,
        double hx, double hy, double nx, double ny) {

    public boolean hit() {
        return victim != 0;
    }
}
