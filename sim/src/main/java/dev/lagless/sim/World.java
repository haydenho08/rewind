package dev.lagless.sim;

import java.util.Collection;
import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The whole game state and the rules that change it. No networking, no threads, no clocks:
 * the caller decides when a tick happens. Given the same sequence of calls, a World always
 * ends up in the same state, which is what makes it easy to unit-test (and to replay on the
 * client for prediction).
 *
 * <p>Combat rules (health, cooldown, death, respawn) live here too. Deciding WHO a shot hits
 * is left to the caller, because on the server that depends on lag compensation: which
 * moment in the past to test the shot against.
 *
 * <p>Not thread-safe by design. On the server exactly one thread (the game loop) owns it.
 */
public final class World {
    /**
     * Spawn points. Deterministic (no Random) so tests and replays are reproducible: a player
     * starts at the point for their id and moves one point along on each respawn.
     */
    private static final double[][] SPAWNS = {
        {150, 150}, {1050, 650}, {1050, 150}, {150, 650},
        {600, 120}, {600, 680}, {120, 400}, {1080, 400},
    };

    /** What happened to one input command. */
    public enum InputResult {
        /** Unknown player, or a duplicate / stale seq: nothing changed. */
        IGNORED,
        APPLIED,
        /** Applied, and it fired a shot: the caller must resolve the hit. */
        FIRED,
    }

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
        double[] spawn = spawnFor(id, 0);
        PlayerState p = new PlayerState(id, name, spawn[0], spawn[1]);
        players.put(id, p);
        return p;
    }

    public boolean removePlayer(int id) {
        return players.remove(id) != null;
    }

    /**
     * Applies one input command for a player. Old seqs are ignored, so a replayed or
     * reordered packet can never move a player twice (or fire twice).
     */
    public InputResult applyInput(int playerId, InputCmd cmd) {
        PlayerState p = players.get(playerId);
        if (p == null || cmd.seq() <= p.lastProcessedSeq()) return InputResult.IGNORED;
        return p.apply(cmd) ? InputResult.FIRED : InputResult.APPLIED;
    }

    /**
     * Applies one hit of {@link SimConfig#SHOT_DAMAGE}. Hitting a player who is already down
     * (say, two shots resolved in the same tick) does nothing.
     *
     * @return true if the hit eliminated the victim (the shooter is credited with a kill)
     */
    public boolean applyHit(int shooterId, int victimId) {
        PlayerState victim = players.get(victimId);
        if (victim == null || !victim.takeDamage(SimConfig.SHOT_DAMAGE)) return false;
        PlayerState shooter = players.get(shooterId);
        if (shooter != null && shooterId != victimId) shooter.addKill();
        return true;
    }

    /** Advances world time by one tick and brings back players whose respawn timer ran out. */
    public void advanceTick() {
        tick++;
        for (PlayerState p : players.values()) {
            if (p.tickRespawnTimer()) {
                double[] spawn = spawnFor(p.id(), p.deaths());
                p.respawnAt(spawn[0], spawn[1]);
            }
        }
    }

    private static double[] spawnFor(int id, int deaths) {
        return SPAWNS[Math.floorMod(id + deaths, SPAWNS.length)];
    }
}
