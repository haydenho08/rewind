package dev.lagless.server.protocol;

import dev.lagless.sim.PlayerState;
import dev.lagless.sim.SimConfig;
import dev.lagless.sim.World;
import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Everything a snapshot says about the world at one tick, in wire units (positions as
 * integers of 1/32 unit). Immutable, so the server can keep a history of them: delta snapshots
 * use an old one as the baseline, and lag compensation rewinds through them.
 *
 * <p>Note what is NOT here: each player's input ack. Only the owner needs their own ack, so it
 * travels in the per-client header instead, and the rest of the snapshot can be shared.
 */
public record SnapshotState(long tick, SortedMap<Integer, PlayerRecord> players) {
    public static final SnapshotState EMPTY = new SnapshotState(0, Collections.emptySortedMap());

    public SnapshotState {
        players = Collections.unmodifiableSortedMap(new TreeMap<>(players));
    }

    /** One player. x and y are world position x 32 (exact: the simulation is quantized). */
    public record PlayerRecord(int id, String name, int x, int y, int hp, int kills, int deaths) {
        public double worldX() {
            return x / (double) SimConfig.POSITION_SCALE;
        }

        public double worldY() {
            return y / (double) SimConfig.POSITION_SCALE;
        }

        public boolean alive() {
            return hp > 0;
        }
    }

    public static SnapshotState capture(World world) {
        SortedMap<Integer, PlayerRecord> out = new TreeMap<>();
        for (PlayerState p : world.players()) {
            out.put(p.id(), new PlayerRecord(p.id(), p.name(), toFixed(p.x()), toFixed(p.y()),
                    p.health(), p.kills(), p.deaths()));
        }
        return new SnapshotState(world.tick(), out);
    }

    /** World units to wire units. The simulation already snaps to 1/32, so this never rounds. */
    public static int toFixed(double v) {
        return (int) Math.round(v * SimConfig.POSITION_SCALE);
    }
}
