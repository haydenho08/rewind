package dev.lagless.sim;

/**
 * Input buttons packed into a bitmask. A bitmask is compact on the wire (one small integer
 * instead of five booleans) and trivially validated: any bit outside {@link #ALL} is invalid.
 * Valve's usercmd does the same with its {@code buttons} field (IN_FORWARD, IN_ATTACK, ...).
 */
public final class Keys {
    private Keys() {}

    public static final int UP = 1;
    public static final int DOWN = 1 << 1;
    public static final int LEFT = 1 << 2;
    public static final int RIGHT = 1 << 3;
    /** Stage 4: "trigger held". The command's {@code aim} says where. */
    public static final int FIRE = 1 << 4;

    public static final int MOVEMENT = UP | DOWN | LEFT | RIGHT;
    public static final int ALL = MOVEMENT | FIRE;

    public static boolean isValid(int keys) {
        return (keys & ~ALL) == 0;
    }

    public static boolean has(int keys, int key) {
        return (keys & key) != 0;
    }
}
