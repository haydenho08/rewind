package dev.lagless.sim;

/**
 * Authoritative state of one player. Mutable, but only ever touched by whoever owns the
 * {@link World} (on the server: the game-loop thread, and nothing else).
 */
public final class PlayerState {
    private final int id;
    private final String name;
    private double x;
    private double y;
    /** Highest input sequence number applied so far (0 = none yet). */
    private int lastProcessedSeq;

    // ---- Stage 4: combat ----
    private int health = SimConfig.MAX_HEALTH;
    private int kills;
    private int deaths;
    /** Ticks until respawn; only meaningful while dead. */
    private int respawnTicks;
    /** Commands until the next shot is allowed (0 = ready). */
    private int fireCooldown;

    PlayerState(int id, String name, double x, double y) {
        this.id = id;
        this.name = name;
        this.x = x;
        this.y = y;
    }

    public int id() { return id; }
    public String name() { return name; }
    public double x() { return x; }
    public double y() { return y; }
    public int lastProcessedSeq() { return lastProcessedSeq; }
    public int health() { return health; }
    public boolean alive() { return health > 0; }
    public int kills() { return kills; }
    public int deaths() { return deaths; }
    public int respawnTicks() { return respawnTicks; }

    /**
     * Applies one command. The seq is acknowledged even while dead, so the client's
     * reconciliation keeps working; a dead player just doesn't move or shoot.
     *
     * @return true if this command fired a shot (trigger held, alive, cooldown ready)
     */
    boolean apply(InputCmd cmd) {
        lastProcessedSeq = cmd.seq();
        if (!alive()) return false;

        // Move first, then shoot: the shot leaves from where this command put us, which is
        // exactly where the shooter's own (predicted) screen showed them.
        double[] p = Movement.step(x, y, cmd.keys(), SimConfig.DT);
        x = p[0];
        y = p[1];

        if (fireCooldown > 0) fireCooldown--;
        if (cmd.fires() && fireCooldown == 0) {
            fireCooldown = SimConfig.FIRE_COOLDOWN_CMDS;
            return true;
        }
        return false;
    }

    /** @return true if this hit eliminated the player */
    boolean takeDamage(int damage) {
        if (!alive()) return false;
        health = Math.max(0, health - damage);
        if (health > 0) return false;
        deaths++;
        respawnTicks = SimConfig.RESPAWN_TICKS;
        return true;
    }

    void addKill() {
        kills++;
    }

    /** Counts down while dead. @return true on the tick the player should respawn. */
    boolean tickRespawnTimer() {
        if (alive()) return false;
        return --respawnTicks <= 0;
    }

    void respawnAt(double sx, double sy) {
        x = sx;
        y = sy;
        health = SimConfig.MAX_HEALTH;
        respawnTicks = 0;
        fireCooldown = 0;
    }
}
