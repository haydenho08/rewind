package dev.lagless.sim;

/**
 * Input keys packed into a bitmask. A bitmask is compact on the wire (one small integer
 * instead of four booleans) and trivially validated: any bit outside {@link #ALL} is invalid.
 */
public final class Keys {
    private Keys() {}

    public static final int UP = 1;
    public static final int DOWN = 1 << 1;
    public static final int LEFT = 1 << 2;
    public static final int RIGHT = 1 << 3;

    public static final int ALL = UP | DOWN | LEFT | RIGHT;

    public static boolean isValid(int keys) {
        return (keys & ~ALL) == 0;
    }

    public static boolean has(int keys, int key) {
        return (keys & key) != 0;
    }
}
