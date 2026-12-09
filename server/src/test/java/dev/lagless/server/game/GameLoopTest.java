package dev.lagless.server.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.lagless.server.TestFrames;
import dev.lagless.server.net.Session;
import dev.lagless.server.protocol.Json;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import dev.lagless.sim.SimConfig;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Drives the game loop one tick at a time on the test thread. EmbeddedChannel is Netty's
 * in-memory channel: whatever the loop sends ends up in a queue we can read back.
 */
class GameLoopTest {
    private final GameLoop loop = new GameLoop(new ServerMetrics());

    /** These tests never ack, so every snapshot is a full one and a fresh decoder is fine. */
    private static List<JsonNode> drain(EmbeddedChannel ch) throws Exception {
        return new TestFrames().drain(ch);
    }

    private static JsonNode lastOfType(List<JsonNode> msgs, String type) {
        JsonNode found = null;
        for (JsonNode m : msgs) if (m.get("t").asText().equals(type)) found = m;
        return found;
    }

    @Test
    void joinSendsWelcomeThenSnapshots() throws Exception {
        EmbeddedChannel ch = new EmbeddedChannel();
        Session s = new Session(ch, 0);
        loop.submit(new GameEvent.Join(s, "alice"));
        loop.tick();

        List<JsonNode> msgs = drain(ch);
        assertEquals("welcome", msgs.get(0).get("t").asText());
        int id = msgs.get(0).get("id").asInt();
        JsonNode snap = lastOfType(msgs, "snapshot");
        assertEquals(1, snap.get("players").size());
        assertEquals(id, snap.get("players").get(0).get("id").asInt());
        assertEquals("alice", snap.get("players").get(0).get("name").asText());
    }

    @Test
    void inputsMoveThePlayerAndAreAcknowledged() throws Exception {
        EmbeddedChannel ch = new EmbeddedChannel();
        Session s = new Session(ch, 0);
        loop.submit(new GameEvent.Join(s, "bob"));
        loop.tick();
        double x0 = lastOfType(drain(ch), "snapshot").get("players").get(0).get("x").asDouble();

        // Three inputs arrive at once (jitter). The input buffer applies them one per tick, so
        // the player moves at a steady pace instead of jumping three steps in one tick.
        for (int seq = 1; seq <= 3; seq++) loop.submit(new GameEvent.Input(s, new InputCmd(seq, Keys.RIGHT)));
        loop.tick();
        JsonNode snap = lastOfType(drain(ch), "snapshot");
        assertEquals(x0 + SimConfig.PLAYER_SPEED * SimConfig.DT, snap.get("players").get(0).get("x").asDouble(), 1e-9);
        assertEquals(1, snap.get("ack").asInt(), "our own input ack travels in the header");

        loop.tick();
        loop.tick();
        snap = lastOfType(drain(ch), "snapshot");
        assertEquals(x0 + 3 * SimConfig.PLAYER_SPEED * SimConfig.DT, snap.get("players").get(0).get("x").asDouble(), 1e-9);
        assertEquals(3, snap.get("ack").asInt());
    }

    @Test
    void clientsThatAckGetDeltasOthersGetFullSnapshots() throws Exception {
        EmbeddedChannel a = new EmbeddedChannel();
        EmbeddedChannel b = new EmbeddedChannel();
        Session sa = new Session(a, 0);
        Session sb = new Session(b, 0);
        TestFrames fa = new TestFrames(); // each client decodes against its own history
        TestFrames fb = new TestFrames();
        loop.submit(new GameEvent.Join(sa, "acker"));
        loop.submit(new GameEvent.Join(sb, "silent"));
        loop.tick();
        long t1 = lastOfType(fa.drain(a), "snapshot").get("tick").asLong();
        fb.drain(b);

        loop.submit(new GameEvent.Ack(sa, t1));
        loop.submit(new GameEvent.Ack(sb, t1 + 1000)); // a tick that doesn't exist yet: ignored
        loop.submit(new GameEvent.Input(sa, new InputCmd(1, Keys.RIGHT)));
        loop.tick();
        JsonNode da = lastOfType(fa.drain(a), "snapshot");
        JsonNode db = lastOfType(fb.drain(b), "snapshot");
        assertEquals(t1, da.get("baseline").asLong(), "delta against the acked tick");
        assertEquals(0, db.get("baseline").asLong(), "no valid ack: full snapshot");
        assertTrue(da.get("bytes").asInt() < db.get("bytes").asInt() / 2,
                "delta " + da.get("bytes") + " bytes vs full " + db.get("bytes"));
        assertEquals(db.get("players"), da.get("players"), "both decode to the same world");
    }

    @Test
    void inputFromSessionThatNeverJoinedIsIgnored() {
        Session stranger = new Session(new EmbeddedChannel(), 0);
        loop.submit(new GameEvent.Input(stranger, new InputCmd(1, Keys.UP)));
        loop.tick();
        assertTrue(loop.worldForTest().players().isEmpty());
    }

    @Test
    void leaveRemovesPlayerAndStopsSnapshots() throws Exception {
        EmbeddedChannel a = new EmbeddedChannel();
        EmbeddedChannel b = new EmbeddedChannel();
        Session sa = new Session(a, 0);
        Session sb = new Session(b, 0);
        loop.submit(new GameEvent.Join(sa, "a"));
        loop.submit(new GameEvent.Join(sb, "b"));
        loop.tick();
        assertEquals(2, lastOfType(drain(b), "snapshot").get("players").size());

        loop.submit(new GameEvent.Leave(sa));
        drain(a);
        loop.tick();
        assertEquals(1, lastOfType(drain(b), "snapshot").get("players").size());
        assertNull(lastOfType(drain(a), "snapshot"), "departed session gets no more snapshots");
    }

    @Test
    void serverFullRejectsExtraPlayers() throws Exception {
        for (int i = 0; i < GameLoop.MAX_PLAYERS; i++) {
            loop.submit(new GameEvent.Join(new Session(new EmbeddedChannel(), 0), "p" + i));
        }
        EmbeddedChannel extra = new EmbeddedChannel();
        loop.submit(new GameEvent.Join(new Session(extra, 0), "late"));
        loop.tick();

        assertEquals(GameLoop.MAX_PLAYERS, loop.worldForTest().players().size());
        List<JsonNode> msgs = drain(extra);
        assertEquals("error", msgs.get(0).get("t").asText());
        assertFalse(extra.isActive(), "connection closed");
    }
}
