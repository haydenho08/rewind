package dev.lagless.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.lagless.server.game.ShotEvent;
import dev.lagless.server.protocol.Json;
import dev.lagless.server.protocol.SnapshotCodec;
import dev.lagless.server.protocol.SnapshotHistory;
import dev.lagless.server.protocol.SnapshotState.PlayerRecord;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import java.util.ArrayList;
import java.util.List;

/**
 * Test helper: reads what the server sent on an in-memory channel. JSON text frames are parsed
 * as is; binary snapshots are decoded (against this client's own history, like a real client)
 * and turned into JSON in the pre-Stage-5 shape, so tests can keep asserting on fields:
 * {@code {t:"snapshot", tick, baseline, ack, bytes, players:[{id,name,x,y,hp,k,d}], shots:[...]}}.
 */
public final class TestFrames {
    private final SnapshotHistory history = new SnapshotHistory();
    /** Newest tick decoded: what a real client acks so the server sends deltas. */
    public volatile long newestTick;

    public List<JsonNode> drain(EmbeddedChannel ch) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        WebSocketFrame f;
        while ((f = ch.readOutbound()) != null) {
            try {
                if (f instanceof TextWebSocketFrame t) out.add(Json.MAPPER.readTree(t.text()));
                else if (f instanceof BinaryWebSocketFrame b) out.add(snapshot(ByteBufUtil.getBytes(b.content())));
            } finally {
                f.release();
            }
        }
        return out;
    }

    public ObjectNode snapshot(byte[] bytes) throws Exception {
        SnapshotCodec.Decoded d = SnapshotCodec.decode(bytes, history::get);
        if (d == null) throw new AssertionError("snapshot baseline not in client history");
        history.record(d.state());
        newestTick = Math.max(newestTick, d.tick());
        ObjectNode n = Json.MAPPER.createObjectNode();
        n.put("t", "snapshot");
        n.put("tick", d.tick());
        n.put("baseline", d.baselineTick());
        n.put("ack", d.ack());
        n.put("bytes", bytes.length);
        ArrayNode players = n.putArray("players");
        for (PlayerRecord p : d.state().players().values()) {
            ObjectNode pn = players.addObject();
            pn.put("id", p.id());
            pn.put("name", p.name());
            pn.put("x", p.worldX());
            pn.put("y", p.worldY());
            pn.put("hp", p.hp());
            pn.put("k", p.kills());
            pn.put("d", p.deaths());
        }
        if (!d.shots().isEmpty()) {
            ArrayNode shots = n.putArray("shots");
            for (ShotEvent s : d.shots()) {
                ObjectNode sn = shots.addObject();
                sn.put("by", s.shooter());
                sn.put("seq", s.seq());
                sn.put("x1", s.x1());
                sn.put("y1", s.y1());
                sn.put("x2", s.x2());
                sn.put("y2", s.y2());
                if (!Double.isNaN(s.rewindMs())) sn.put("rw", s.rewindMs());
                if (s.hit()) {
                    sn.put("hit", s.victim());
                    sn.put("kill", s.kill());
                    sn.put("hx", s.hx());
                    sn.put("hy", s.hy());
                    sn.put("nx", s.nx());
                    sn.put("ny", s.ny());
                }
            }
        }
        return n;
    }
}
