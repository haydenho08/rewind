package dev.lagless.server.game;

import dev.lagless.sim.Hitscan.Target;
import dev.lagless.sim.PlayerState;
import dev.lagless.sim.World;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lag compensation (Valve: "Lag Compensation"; Gambetta part 4).
 *
 * <p>The problem: when you fire, your screen shows other players about
 * {@code RTT/2 + interpolation delay} in the past (entity interpolation draws them between two
 * old snapshots). By the time your shot reaches the server, the target has moved on. If the
 * server tested the shot against where targets are NOW, you would have to aim ahead of what
 * you see, by a different amount for every ping: hitscan would feel broken.
 *
 * <p>The fix: the server keeps a short history of where every player was at each tick (exactly
 * the positions it put in that tick's snapshot). The shot command says which fractional tick
 * the shooter was looking at ({@code viewTick}, the client's interpolation render time). The
 * server reconstructs the targets at that moment, blending the two recorded ticks around it with
 * the SAME linear interpolation the client used, and tests the ray against those. "If it looked
 * like a hit on your screen, it is a hit."
 *
 * <p>The cost ("shot around the corner"): the victim gets hit where they WERE, which on their
 * own screen might be after they reached cover. Lag compensation moves unfairness from the
 * shooter to the victim. {@link #MAX_REWIND_TICKS} caps how far back anyone can reach.
 *
 * <p>Only OTHER players are rewound. The shooter fires from their present position, which the
 * client predicted exactly (Stage 2), so it matches their screen too.
 *
 * <p>Owned by the game-loop thread, like the World.
 */
final class LagCompensator {
    /** History kept: 32 ticks, a little over 1 s. Must exceed MAX_REWIND_TICKS + 1. */
    static final int HISTORY_TICKS = 32;

    /**
     * The furthest back a shot may rewind: 15 ticks = 500 ms behind the newest snapshot. That
     * covers RTT + interpolation delay + jitter buffer for bad but playable connections. A
     * client claiming an older view is clamped to this (Valve's equivalent is sv_maxunlag), so
     * a high-ping player, or a cheater lying about viewTick, can't hit people seconds after
     * they moved away.
     */
    static final int MAX_REWIND_TICKS = 15;

    private record Pose(double x, double y, boolean alive) {}

    private record Frame(long tick, Map<Integer, Pose> poses) {}

    /** Ring buffer indexed by tick % HISTORY_TICKS. */
    private final Frame[] ring = new Frame[HISTORY_TICKS];

    /**
     * Records the world as it is at the end of a tick: the same moment, and therefore the same
     * positions, as the snapshot sent to clients for that tick.
     */
    void record(World world) {
        Map<Integer, Pose> poses = new HashMap<>();
        for (PlayerState p : world.players()) poses.put(p.id(), new Pose(p.x(), p.y(), p.alive()));
        ring[slot(world.tick())] = new Frame(world.tick(), poses);
    }

    /** Clamps a client-claimed view tick into [latestTick - MAX_REWIND_TICKS, latestTick]. */
    static double clampViewTick(double viewTick, long latestTick) {
        return Math.max(latestTick - MAX_REWIND_TICKS, Math.min(latestTick, viewTick));
    }

    /**
     * Where everyone was at fractional tick {@code viewTick}, or null if that moment is not in
     * the history (the server just started). Only players who were alive then are returned, so
     * you can't hit someone who was already down on your screen.
     */
    List<Target> targetsAt(double viewTick) {
        long ta = (long) Math.floor(viewTick);
        Frame a = frame(ta);
        if (a == null) return null;
        Frame b = frame(ta + 1);
        double f = viewTick - ta; // fraction of the way from tick ta to ta + 1

        List<Target> out = new ArrayList<>();
        for (Map.Entry<Integer, Pose> e : a.poses().entrySet()) {
            Pose pa = e.getValue();
            if (!pa.alive()) continue;
            Pose pb = b == null ? null : b.poses().get(e.getKey());
            if (pb == null || f == 0) {
                out.add(new Target(e.getKey(), pa.x(), pa.y()));
            } else {
                // Same formula, same operation order as the client's EntityInterpolator.
                out.add(new Target(e.getKey(), pa.x() + (pb.x() - pa.x()) * f, pa.y() + (pb.y() - pa.y()) * f));
            }
        }
        out.sort((p, q) -> Integer.compare(p.id(), q.id())); // deterministic tie-breaks
        return out;
    }

    private Frame frame(long tick) {
        if (tick < 0) return null;
        Frame f = ring[slot(tick)];
        return f != null && f.tick() == tick ? f : null;
    }

    private static int slot(long tick) {
        return (int) Math.floorMod(tick, (long) HISTORY_TICKS);
    }
}
