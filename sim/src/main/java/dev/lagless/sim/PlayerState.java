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

    void apply(InputCmd cmd) {
        double[] p = Movement.step(x, y, cmd.keys(), SimConfig.DT);
        x = p[0];
        y = p[1];
        lastProcessedSeq = cmd.seq();
    }
}
