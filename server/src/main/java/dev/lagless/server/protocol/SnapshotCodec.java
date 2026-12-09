package dev.lagless.server.protocol;

import dev.lagless.server.game.ShotEvent;
import dev.lagless.server.protocol.SnapshotState.PlayerRecord;
import dev.lagless.sim.SimConfig;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.LongFunction;

/**
 * Binary snapshot encoding with delta compression (Quake 3 style).
 *
 * <p>A snapshot message is a small per-client HEADER plus a BODY:
 * <pre>
 *   header: type u8 | tick u32 | baselineTick u32 (0 = full snapshot) | ack u32
 *   body:   count u16, then per changed player: id u16 | mask u8 | [x u16, y u16] [hp u8]
 *                                                [kills u16, deaths u16] [nameLen u8, name]
 *           count u16, then per removed player: id u16
 *           count u16, then per shot: shooter u16 | seq u32 | x1 y1 x2 y2 i16 | flags u8
 *                                     | [rewind u16] | [victim u16 | hx hy f64 | nx ny u16]
 * </pre>
 * The body is the difference between the current state and a BASELINE: a state the client has
 * told us (acked) it holds. Fields equal to the baseline are left out, players equal to it are
 * left out entirely, and a player missing from the baseline is sent whole. A full snapshot is
 * simply a delta against the empty state, so there is only one code path.
 *
 * <p>Why the client's ACKED state and not "the previous snapshot"? Because snapshots can be
 * lost (by the network simulator now, by UDP one day) or skipped (the server drops snapshots
 * for a slow client). A delta against something the client never received is undecodable; a
 * delta against something it acknowledged always works.
 *
 * <p>The body depends only on (current, baseline), not on who receives it, so clients that
 * acked the same tick share one encoded body. Only the 13-byte header is per client.
 */
public final class SnapshotCodec {
    private SnapshotCodec() {}

    public static byte[] header(long tick, long baselineTick, int ack) {
        ByteBuffer b = ByteBuffer.allocate(Wire.SNAPSHOT_HEADER_BYTES);
        b.put((byte) Wire.SNAPSHOT).putInt((int) tick).putInt((int) baselineTick).putInt(ack);
        return b.array();
    }

    /** @param baseline the state the client holds, or null for a full snapshot */
    public static byte[] body(SnapshotState current, SnapshotState baseline, List<ShotEvent> shots) {
        SnapshotState base = baseline == null ? SnapshotState.EMPTY : baseline;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
            DataOutputStream out = new DataOutputStream(bytes);

            List<PlayerRecord> changed = new ArrayList<>();
            List<Integer> masks = new ArrayList<>();
            for (PlayerRecord p : current.players().values()) {
                int mask = changedFields(base.players().get(p.id()), p);
                if (mask != 0) {
                    changed.add(p);
                    masks.add(mask);
                }
            }
            out.writeShort(changed.size());
            for (int i = 0; i < changed.size(); i++) writePlayer(out, changed.get(i), masks.get(i));

            List<Integer> removed = new ArrayList<>();
            for (Integer id : base.players().keySet()) if (!current.players().containsKey(id)) removed.add(id);
            out.writeShort(removed.size());
            for (int id : removed) out.writeShort(id);

            out.writeShort(shots.size());
            for (ShotEvent s : shots) writeShot(out, s);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e); // a ByteArrayOutputStream never throws
        }
    }

    /** Which fields differ from the baseline's copy of this player (all of them if it had none). */
    static int changedFields(PlayerRecord before, PlayerRecord now) {
        // Missing from the baseline, or a different player under a reused id: send everything.
        if (before == null || !before.name().equals(now.name())) return Wire.F_ALL;
        int mask = 0;
        if (before.x() != now.x() || before.y() != now.y()) mask |= Wire.F_POS;
        if (before.hp() != now.hp()) mask |= Wire.F_HP;
        if (before.kills() != now.kills() || before.deaths() != now.deaths()) mask |= Wire.F_SCORE;
        return mask;
    }

    private static void writePlayer(DataOutputStream out, PlayerRecord p, int mask) throws IOException {
        out.writeShort(p.id());
        out.writeByte(mask);
        if ((mask & Wire.F_POS) != 0) {
            out.writeShort(p.x());
            out.writeShort(p.y());
        }
        if ((mask & Wire.F_HP) != 0) out.writeByte(p.hp());
        if ((mask & Wire.F_SCORE) != 0) {
            out.writeShort(p.kills());
            out.writeShort(p.deaths());
        }
        if ((mask & Wire.F_NAME) != 0) {
            byte[] name = p.name().getBytes(StandardCharsets.UTF_8);
            out.writeByte(name.length);
            out.write(name);
        }
    }

    private static void writeShot(DataOutputStream out, ShotEvent s) throws IOException {
        out.writeShort(s.shooter());
        out.writeInt(s.seq());
        out.writeShort(tracer(s.x1()));
        out.writeShort(tracer(s.y1()));
        out.writeShort(tracer(s.x2()));
        out.writeShort(tracer(s.y2()));
        boolean rewound = !Double.isNaN(s.rewindMs());
        int flags = (rewound ? Wire.S_REWOUND : 0) | (s.hit() ? Wire.S_HIT : 0) | (s.kill() ? Wire.S_KILL : 0);
        out.writeByte(flags);
        if (rewound) out.writeShort((int) Math.round(s.rewindMs() * Wire.REWIND_SCALE));
        if (s.hit()) {
            out.writeShort(s.victim());
            out.writeDouble(s.hx()); // full precision: the shooter compares it with its own view
            out.writeDouble(s.hy());
            out.writeShort(SnapshotState.toFixed(s.nx()));
            out.writeShort(SnapshotState.toFixed(s.ny()));
        }
    }

    private static int tracer(double v) {
        long q = Math.round(v * Wire.TRACER_SCALE);
        return (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, q));
    }

    // ---- Decoding (used by the Java bot and tests; the browser has its own decoder) ----

    public record Decoded(long tick, long baselineTick, int ack, SnapshotState state, List<ShotEvent> shots) {}

    /**
     * Decodes a snapshot message against the receiver's history.
     *
     * @return the decoded snapshot, or null if its baseline is not in {@code history} (the
     *     receiver must then not ack it; the server will send a delta it can decode)
     */
    public static Decoded decode(byte[] msg, LongFunction<SnapshotState> history) throws ProtocolException {
        try {
            ByteBuffer b = ByteBuffer.wrap(msg);
            if (b.get() != Wire.SNAPSHOT) throw new ProtocolException("not a snapshot");
            long tick = Integer.toUnsignedLong(b.getInt());
            long baselineTick = Integer.toUnsignedLong(b.getInt());
            int ack = b.getInt();
            SnapshotState base = baselineTick == 0 ? SnapshotState.EMPTY : history.apply(baselineTick);
            if (base == null) return null;

            SortedMap<Integer, PlayerRecord> players = new TreeMap<>(base.players());
            int changed = Short.toUnsignedInt(b.getShort());
            for (int i = 0; i < changed; i++) {
                int id = Short.toUnsignedInt(b.getShort());
                int mask = Byte.toUnsignedInt(b.get());
                PlayerRecord old = players.get(id);
                if (old == null && (mask & Wire.F_NAME) == 0) throw new ProtocolException("delta for unknown player " + id);
                int x = old == null ? 0 : old.x();
                int y = old == null ? 0 : old.y();
                int hp = old == null ? 0 : old.hp();
                int kills = old == null ? 0 : old.kills();
                int deaths = old == null ? 0 : old.deaths();
                String name = old == null ? "" : old.name();
                if ((mask & Wire.F_POS) != 0) {
                    x = Short.toUnsignedInt(b.getShort());
                    y = Short.toUnsignedInt(b.getShort());
                }
                if ((mask & Wire.F_HP) != 0) hp = Byte.toUnsignedInt(b.get());
                if ((mask & Wire.F_SCORE) != 0) {
                    kills = Short.toUnsignedInt(b.getShort());
                    deaths = Short.toUnsignedInt(b.getShort());
                }
                if ((mask & Wire.F_NAME) != 0) {
                    byte[] n = new byte[Byte.toUnsignedInt(b.get())];
                    b.get(n);
                    name = new String(n, StandardCharsets.UTF_8);
                }
                players.put(id, new PlayerRecord(id, name, x, y, hp, kills, deaths));
            }
            int removed = Short.toUnsignedInt(b.getShort());
            for (int i = 0; i < removed; i++) players.remove(Short.toUnsignedInt(b.getShort()));

            int shotCount = Short.toUnsignedInt(b.getShort());
            List<ShotEvent> shots = new ArrayList<>(shotCount);
            for (int i = 0; i < shotCount; i++) shots.add(readShot(b, tick));
            if (b.hasRemaining()) throw new ProtocolException("trailing bytes");
            return new Decoded(tick, baselineTick, ack, new SnapshotState(tick, players), shots);
        } catch (BufferUnderflowException e) {
            throw new ProtocolException("truncated snapshot");
        }
    }

    private static ShotEvent readShot(ByteBuffer b, long tick) {
        int shooter = Short.toUnsignedInt(b.getShort());
        int seq = b.getInt();
        double x1 = b.getShort() / (double) Wire.TRACER_SCALE;
        double y1 = b.getShort() / (double) Wire.TRACER_SCALE;
        double x2 = b.getShort() / (double) Wire.TRACER_SCALE;
        double y2 = b.getShort() / (double) Wire.TRACER_SCALE;
        int flags = Byte.toUnsignedInt(b.get());
        double rewind = (flags & Wire.S_REWOUND) != 0 ? Short.toUnsignedInt(b.getShort()) / (double) Wire.REWIND_SCALE : Double.NaN;
        if ((flags & Wire.S_HIT) == 0) return new ShotEvent(tick, shooter, seq, x1, y1, x2, y2, 0, false, rewind, 0, 0, 0, 0);
        int victim = Short.toUnsignedInt(b.getShort());
        double hx = b.getDouble();
        double hy = b.getDouble();
        double nx = Short.toUnsignedInt(b.getShort()) / (double) SimConfig.POSITION_SCALE;
        double ny = Short.toUnsignedInt(b.getShort()) / (double) SimConfig.POSITION_SCALE;
        return new ShotEvent(tick, shooter, seq, x1, y1, x2, y2, victim, (flags & Wire.S_KILL) != 0, rewind, hx, hy, nx, ny);
    }
}
