package dev.lagless.server.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.server.game.ShotEvent;
import dev.lagless.server.protocol.SnapshotState.PlayerRecord;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class SnapshotCodecTest {
    static PlayerRecord rec(int id, String name, double x, double y, int hp, int k, int d) {
        return new PlayerRecord(id, name, SnapshotState.toFixed(x), SnapshotState.toFixed(y), hp, k, d);
    }

    static SnapshotState state(long tick, PlayerRecord... ps) {
        Map<Integer, PlayerRecord> m = new TreeMap<>();
        for (PlayerRecord p : ps) m.put(p.id(), p);
        return new SnapshotState(tick, new TreeMap<>(m));
    }

    private static byte[] message(SnapshotState cur, SnapshotState base, int ack, List<ShotEvent> shots) {
        byte[] h = SnapshotCodec.header(cur.tick(), base == null ? 0 : base.tick(), ack);
        byte[] b = SnapshotCodec.body(cur, base, shots);
        byte[] out = new byte[h.length + b.length];
        System.arraycopy(h, 0, out, 0, h.length);
        System.arraycopy(b, 0, out, h.length, b.length);
        return out;
    }

    private final SnapshotHistory clientHistory = new SnapshotHistory();

    private SnapshotCodec.Decoded receive(byte[] msg) throws Exception {
        SnapshotCodec.Decoded d = SnapshotCodec.decode(msg, clientHistory::get);
        if (d != null) clientHistory.record(d.state());
        return d;
    }

    @Test
    void fullSnapshotRoundTripsExactly() throws Exception {
        SnapshotState s = state(10, rec(1, "ana", 100.03125, 99.5, 100, 2, 1), rec(7, "bo", 1184, 16, 25, 0, 3));
        SnapshotCodec.Decoded d = receive(message(s, null, 42, List.of()));
        assertEquals(s, d.state());
        assertEquals(42, d.ack());
        assertEquals(0, d.baselineTick());
    }

    @Test
    void deltaSendsOnlyWhatChanged() throws Exception {
        SnapshotState t1 = state(1, rec(1, "ana", 100, 100, 100, 0, 0), rec(2, "bo", 200, 300, 100, 0, 0));
        SnapshotState t2 = state(2, rec(1, "ana", 107.5, 100, 100, 0, 0), rec(2, "bo", 200, 300, 100, 0, 0));
        receive(message(t1, null, 0, List.of()));
        byte[] delta = message(t2, t1, 0, List.of());
        // header 13 + changed count 2 + (id 2 + mask 1 + x,y 4) for ana only + removed 2 + shots 2
        assertEquals(13 + 2 + 7 + 2 + 2, delta.length);
        assertEquals(t2, receive(delta).state());
    }

    @Test
    void joinsLeavesAndScoreChangesSurviveDeltas() throws Exception {
        SnapshotState t1 = state(1, rec(1, "ana", 100, 100, 100, 0, 0), rec(2, "bo", 200, 300, 100, 0, 0));
        SnapshotState t2 = state(2, rec(2, "bo", 200, 300, 75, 1, 0), rec(3, "cy", 600, 400, 100, 0, 0));
        receive(message(t1, null, 0, List.of()));
        assertEquals(t2, receive(message(t2, t1, 0, List.of())).state());
    }

    @Test
    void anUnknownBaselineCannotBeDecoded() throws Exception {
        SnapshotState t1 = state(1, rec(1, "ana", 100, 100, 100, 0, 0));
        SnapshotState t2 = state(2, rec(1, "ana", 110, 100, 100, 0, 0));
        // The client never received t1 (lost), so it must not decode or ack t2.
        assertNull(receive(message(t2, t1, 0, List.of())));
    }

    @Test
    void shotsRoundTripWithExactRewoundHitbox() throws Exception {
        SnapshotState s = state(5, rec(1, "ana", 100, 100, 100, 0, 0));
        ShotEvent hit = new ShotEvent(5, 1, 77, 100, 100, 450.3, -20.06, 2, true, 266.66, 451.2345678901, 99.87654321, 470, 100.5);
        ShotEvent miss = new ShotEvent(5, 1, 83, 100, 100, 1100, 100, 0, false, Double.NaN, 0, 0, 0, 0);
        List<ShotEvent> got = receive(message(s, null, 0, List.of(hit, miss))).shots();
        ShotEvent h = got.get(0);
        assertEquals(451.2345678901, h.hx(), "rewound hitbox is sent at full precision");
        assertEquals(99.87654321, h.hy());
        assertEquals(266.7, h.rewindMs(), 1e-9, "rewind time in 0.1 ms steps");
        assertEquals(-20.0, h.y2(), "tracer ends are 1/8-unit and may leave the arena");
        assertTrue(h.kill());
        assertTrue(Double.isNaN(got.get(1).rewindMs()));
        assertEquals(0, got.get(1).victim());
    }

    @Test
    void thirtyTwoMovingPlayersFitInAFewHundredBytes() {
        PlayerRecord[] before = new PlayerRecord[32];
        PlayerRecord[] after = new PlayerRecord[32];
        for (int i = 0; i < 32; i++) {
            before[i] = rec(i + 1, "player" + i, 100 + i * 30, 200, 100, 0, 0);
            after[i] = rec(i + 1, "player" + i, 107.5 + i * 30, 200, 100, 0, 0);
        }
        int full = SnapshotCodec.body(state(2, after), null, List.of()).length;
        int delta = SnapshotCodec.body(state(2, after), state(1, before), List.of()).length;
        // Full: 32 x (2+1+4+1+4+1+7 name) + 6 = 646. Delta (everyone moving): 32 x 7 + 6 = 230.
        assertEquals(6 + 32 * 7, delta);
        assertTrue(full > 600 && full < 700, "full body " + full);
    }
}
