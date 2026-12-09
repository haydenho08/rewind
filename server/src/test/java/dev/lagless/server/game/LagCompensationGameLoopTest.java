package dev.lagless.server.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.lagless.server.net.Session;
import dev.lagless.server.protocol.Json;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import dev.lagless.sim.SimConfig;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Lag compensation end to end through the real game loop: a shooter standing still fires at a
 * target walking left, aiming at where the target was some ticks ago, i.e. where an
 * interpolating client with some latency would have drawn it.
 */
class LagCompensationGameLoopTest {
    private static final double STEP = SimConfig.PLAYER_SPEED * SimConfig.DT;

    private final GameLoop loop = new GameLoop(new ServerMetrics());
    private final EmbeddedChannel shooterCh = new EmbeddedChannel();
    private final Session shooter = new Session(shooterCh, 0);
    private final Session target = new Session(new EmbeddedChannel(), 0);
    /** Target position in each tick's snapshot: what a client could have drawn. */
    private final Map<Long, double[]> targetAt = new HashMap<>();
    private int targetSeq;
    private JsonNode lastSnapshot;

    private void tickWithTargetWalkingLeft() throws Exception {
        loop.submit(new GameEvent.Input(target, new InputCmd(++targetSeq, Keys.LEFT)));
        loop.tick();
        readSnapshot();
    }

    private void readSnapshot() throws Exception {
        TextWebSocketFrame f;
        while ((f = shooterCh.readOutbound()) != null) {
            JsonNode m = Json.MAPPER.readTree(f.text());
            f.release();
            if (!m.get("t").asText().equals("snapshot")) continue;
            lastSnapshot = m;
            for (JsonNode p : m.get("players")) {
                if (p.get("id").asInt() == 2) targetAt.put(m.get("tick").asLong(), new double[] {p.get("x").asDouble(), p.get("y").asDouble()});
            }
        }
    }

    private long latestTick() {
        return lastSnapshot.get("tick").asLong();
    }

    private double[] shooterPos() {
        JsonNode p = lastSnapshot.get("players").get(0);
        return new double[] {p.get("x").asDouble(), p.get("y").asDouble()};
    }

    /** Fires at where the target was at {@code seenTick}, optionally telling the server so. */
    private JsonNode fireAtTargetAsSeenAt(long seenTick, int seq, boolean sendViewTick) throws Exception {
        double[] s = shooterPos();
        double[] t = targetAt.get(seenTick);
        double aim = Math.atan2(t[1] - s[1], t[0] - s[0]);
        loop.submit(new GameEvent.Input(shooter, new InputCmd(seq, Keys.FIRE, aim, sendViewTick ? seenTick : Double.NaN)));
        tickWithTargetWalkingLeft();
        assertNotNull(lastSnapshot.get("shots"), "the shot is reported in the snapshot");
        return lastSnapshot.get("shots").get(0);
    }

    private void setUp() throws Exception {
        loop.submit(new GameEvent.Join(shooter, "shooter")); // id 1, spawns at (150, 150)
        loop.submit(new GameEvent.Join(target, "target"));   // id 2, spawns at (1050, 650)
        for (int i = 0; i < 20; i++) tickWithTargetWalkingLeft();
    }

    @Test
    void aimingAtWhatYouSawHitsWhenTheServerRewinds() throws Exception {
        setUp();
        long seen = latestTick() - 8; // ~267 ms in the past: latency + interpolation delay
        JsonNode shot = fireAtTargetAsSeenAt(seen, 1, true);

        assertEquals(2, shot.get("hit").asInt());
        assertEquals((latestTick() - 1 - seen) * 1000.0 / SimConfig.TICK_RATE, shot.get("rw").asDouble(), 0.01);
        JsonNode victim = lastSnapshot.get("players").get(1);
        assertEquals(SimConfig.MAX_HEALTH - SimConfig.SHOT_DAMAGE, victim.get("hp").asInt());

        // The server's rewound hitbox is exactly what the shooter saw...
        assertEquals(targetAt.get(seen)[0], shot.get("hx").asDouble(), 1e-9);
        // ...while the victim, on the server, had already moved on: "shot around the corner".
        double moved = shot.get("hx").asDouble() - shot.get("nx").asDouble();
        // Exactly the 8 steps it walked since the tick the shooter saw (the shooter, id 1, is
        // processed before the target, id 2, within the tick, so the target hasn't moved yet).
        assertEquals(8 * STEP, moved, 1e-9, "victim was hit " + moved + " units behind where they really were");
    }

    @Test
    void withoutRewindingTheSameShotMisses() throws Exception {
        setUp();
        JsonNode shot = fireAtTargetAsSeenAt(latestTick() - 8, 1, false);
        assertNull(shot.get("hit"), "the target has walked out of the line of fire");
        assertNull(shot.get("rw"), "not lag-compensated");
        assertEquals(SimConfig.MAX_HEALTH, lastSnapshot.get("players").get(1).get("hp").asInt());
    }

    @Test
    void viewsOlderThanTheRewindLimitAreClamped() throws Exception {
        setUp();
        // Claim to have seen the target 18 ticks (600 ms) ago: past the 500 ms limit.
        long seen = latestTick() - 18;
        JsonNode shot = fireAtTargetAsSeenAt(seen, 1, true);
        assertNull(shot.get("hit"), "clamped to 15 ticks back, where the target already wasn't");
        assertEquals(LagCompensator.MAX_REWIND_TICKS * 1000.0 / SimConfig.TICK_RATE, shot.get("rw").asDouble(), 0.01);
    }

    @Test
    void fourHitsEliminateRespawnAndScore() throws Exception {
        setUp();
        int seq = 0;
        boolean killed = false;
        for (int shot = 0; shot < 4; shot++) {
            JsonNode s = fireAtTargetAsSeenAt(latestTick(), ++seq, true);
            assertEquals(2, s.get("hit").asInt());
            killed = s.get("kill").asBoolean();
            // Wait out the fire cooldown (holding nothing).
            for (int i = 1; i < SimConfig.FIRE_COOLDOWN_CMDS; i++) {
                loop.submit(new GameEvent.Input(shooter, new InputCmd(++seq, 0)));
                tickWithTargetWalkingLeft();
            }
        }
        assertTrue(killed);
        JsonNode players = lastSnapshot.get("players");
        assertEquals(1, players.get(0).get("k").asInt());
        assertEquals(1, players.get(1).get("d").asInt());
        assertEquals(0, players.get(1).get("hp").asInt());

        for (int i = 0; i < SimConfig.RESPAWN_TICKS; i++) tickWithTargetWalkingLeft();
        assertEquals(SimConfig.MAX_HEALTH, lastSnapshot.get("players").get(1).get("hp").asInt(), "respawned");
        assertFalse(lastSnapshot.has("shots"), "no shots this tick, so no shots field");
    }
}
