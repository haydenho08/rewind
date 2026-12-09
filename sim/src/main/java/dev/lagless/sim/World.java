package dev.lagless.sim;

import java.util.Collection;
import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The whole game state and the rules that change it. No networking, no threads, no clocks:
 * the caller decides when a tick happens. Given the same sequence of calls, a World always
 * ends up in the same state, which is what makes it easy to unit-test (and, in Stage 2,
 * to replay on the client).
 *
 * <p>Not thread-safe by design. On the server exactly one thread (the game loop) owns it.
 */
public final class World {
    /**
     * Spawn points, picked by player id. Deterministic (no Random) so tests and replays are
     * reproducible.
     */
    private static final double[][] SPAWNS = {
        {150, 150}, {1050, 650}, {1050, 150}, {150, 650},
        {600, 120}, {600, 680}, {120, 400}, {1080, 400},
    };

    /** TreeMap so iteration order (and therefore snapshot order) is deterministic. */
    private final SortedMap<Integer, PlayerState> players = new TreeMap<>();
    private long tick;

    public long tick() { return tick; }

    public Collection<PlayerState> players() {
        return Collections.unmodifiableCollection(players.values());
    }

    public PlayerState player(int id) { return players.get(id); }

    public PlayerState addPlayer(int id, String name) {
        if (players.containsKey(id)) throw new IllegalStateException("duplicate player " + id);
        double[] spawn = SPAWNS[Math.floorMod(id, SPAWNS.length)];
        PlayerState p = new PlayerState(id, name, spawn[0], spawn[1]);
        players.put(id, p);
        return p;
    }

    public boolean removePlayer(int id) {
        return players.remove(id) != null;
    }

    /**
     * Applies one input command for a player.
     *
     * @return false if the command was ignored: unknown player, or a duplicate/stale
     *     sequence number (seq <= last processed). Ignoring old seqs means a replayed or
     *     reordered packet can never move a player twice.
     */
    public boolean applyInput(int playerId, InputCmd cmd) {
        PlayerState p = players.get(playerId);
        if (p == null || cmd.seq() <= p.lastProcessedSeq()) return false;
        p.apply(cmd);
        return true;
    }

    /** Advances world time by one tick. (Stage 4 adds projectiles/respawns here.) */
    public void advanceTick() {
        tick++;
    }
}
