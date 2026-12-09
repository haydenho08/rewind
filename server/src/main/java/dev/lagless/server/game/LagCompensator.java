package dev.lagless.server.game;

import dev.lagless.server.protocol.SnapshotHistory;
import dev.lagless.server.protocol.SnapshotState;
import dev.lagless.server.protocol.SnapshotState.PlayerRecord;
import dev.lagless.sim.Hitscan.Target;
import java.util.ArrayList;
import java.util.List;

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
 * the snapshot states it sent, see {@link SnapshotHistory}). The shot command says which fractional tick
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
    /**
     * The furthest back a shot may rewind: 15 ticks = 500 ms behind the newest snapshot. That
     * covers RTT + interpolation delay + jitter buffer for bad but playable connections. A
     * client claiming an older view is clamped to this (Valve's equivalent is sv_maxunlag), so
     * a high-ping player, or a cheater lying about viewTick, can't hit people seconds after
     * they moved away.
     */
    static final int MAX_REWIND_TICKS = 15;

    /**
     * Stage 5: the history we rewind through is literally the list of snapshot states we sent
     * (the same ones delta compression uses as baselines). One source of truth for "what the
     * clients saw".
     */
    private final SnapshotHistory history;

    LagCompensator(SnapshotHistory history) {
        this.history = history;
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
        SnapshotState a = history.get(ta);
        if (a == null) return null;
        SnapshotState b = history.get(ta + 1);
        double f = viewTick - ta; // fraction of the way from tick ta to ta + 1

        List<Target> out = new ArrayList<>();
        for (PlayerRecord pa : a.players().values()) { // sorted by id: deterministic tie-breaks
            if (!pa.alive()) continue;
            PlayerRecord pb = b == null ? null : b.players().get(pa.id());
            if (pb == null || f == 0) {
                out.add(new Target(pa.id(), pa.worldX(), pa.worldY()));
            } else {
                // Same formula, same operation order as the client's EntityInterpolator.
                double x = pa.worldX() + (pb.worldX() - pa.worldX()) * f;
                double y = pa.worldY() + (pb.worldY() - pa.worldY()) * f;
                out.add(new Target(pa.id(), x, y));
            }
        }
        return out;
    }
}
