package dev.lagless.server.protocol;

/**
 * Constants of the binary wire format (Stage 5). See docs/protocol.md for the byte layouts.
 *
 * <p>Only the high-rate messages are binary: input (client to server, 30/s) and snapshot
 * (server to client, 30/s). Rare control messages (join, welcome, ping, stats, error) stay
 * JSON text frames, because readability is worth more than bytes at a few messages a second.
 *
 * <p>All multi-byte numbers are big-endian ("network byte order"; Java's DataOutputStream and
 * JavaScript's DataView both default to it).
 */
public final class Wire {
    private Wire() {}

    /** First byte of every binary message. */
    public static final int SNAPSHOT = 1;
    public static final int INPUT = 2;

    /** type u8 + tick u32 + baselineTick u32 + ack u32. */
    public static final int SNAPSHOT_HEADER_BYTES = 13;

    /** Per-player field mask in a snapshot: which fields follow. NAME marks a new player (all fields). */
    public static final int F_POS = 1;
    public static final int F_HP = 2;
    public static final int F_SCORE = 4;
    public static final int F_NAME = 8;
    public static final int F_ALL = F_POS | F_HP | F_SCORE | F_NAME;

    /** Shot flags. */
    public static final int S_REWOUND = 1;
    public static final int S_HIT = 2;
    public static final int S_KILL = 4;

    /** Tracer endpoints are signed 16-bit at 1/8 unit: they can leave the arena (range 1000). */
    public static final int TRACER_SCALE = 8;

    /** Rewind time is sent in tenths of a millisecond (u16: up to 6.5 s). */
    public static final int REWIND_SCALE = 10;

    /** Largest legal input message: 6 + 4 x (4 + 1 + 4 + 1 + 8) = 78 bytes; anything bigger is hostile. */
    public static final int MAX_INPUT_BYTES = 128;
}
