package dev.lagless.server.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.lagless.server.game.ShotEvent;
import dev.lagless.sim.PlayerState;
import dev.lagless.sim.SimConfig;
import dev.lagless.sim.World;
import java.util.List;

/**
 * Encodes server-to-client messages as UTF-8 JSON bytes. See docs/protocol.md.
 *
 * <p>Returning bytes (not frames) lets the game loop encode a snapshot ONCE per tick and
 * share the same bytes with every client, instead of re-serializing per player.
 */
public final class ServerMessages {
    private ServerMessages() {}

    public static byte[] welcome(int playerId) {
        ObjectNode n = obj("welcome");
        n.put("id", playerId);
        n.put("tickRate", SimConfig.TICK_RATE);
        n.put("arenaWidth", SimConfig.ARENA_WIDTH);
        n.put("arenaHeight", SimConfig.ARENA_HEIGHT);
        n.put("playerRadius", SimConfig.PLAYER_RADIUS);
        n.put("playerSpeed", SimConfig.PLAYER_SPEED);
        n.put("maxHealth", SimConfig.MAX_HEALTH);
        n.put("fireCooldown", SimConfig.FIRE_COOLDOWN_CMDS);
        n.put("shotRange", SimConfig.SHOT_RANGE);
        n.put("respawnTicks", SimConfig.RESPAWN_TICKS);
        return bytes(n);
    }

    /**
     * Full world snapshot. Each player carries {@code seq}, the last input the server applied
     * for them. Stage 1 only displays it; Stage 2 uses it for reconciliation. It sits on the
     * player (not the message) so one encoded snapshot can be shared by all clients.
     *
     * <p>Stage 4 adds health and score per player, and the shots resolved this tick. Shots are
     * events, not state: if this snapshot is lost, its tracers are simply never drawn, while
     * health (state) is correct again in the next snapshot.
     */
    public static byte[] snapshot(World world, List<ShotEvent> shots) {
        ObjectNode n = obj("snapshot");
        n.put("tick", world.tick());
        ArrayNode players = n.putArray("players");
        for (PlayerState p : world.players()) {
            ObjectNode pn = players.addObject();
            pn.put("id", p.id());
            pn.put("name", p.name());
            pn.put("x", p.x());
            pn.put("y", p.y());
            pn.put("seq", p.lastProcessedSeq());
            pn.put("hp", p.health());
            pn.put("k", p.kills());
            pn.put("d", p.deaths());
        }
        if (!shots.isEmpty()) {
            ArrayNode sa = n.putArray("shots");
            for (ShotEvent s : shots) {
                ObjectNode sn = sa.addObject();
                sn.put("by", s.shooter());
                sn.put("seq", s.seq());
                sn.put("x1", round2(s.x1()));
                sn.put("y1", round2(s.y1()));
                sn.put("x2", round2(s.x2()));
                sn.put("y2", round2(s.y2()));
                if (!Double.isNaN(s.rewindMs())) sn.put("rw", round2(s.rewindMs()));
                if (s.hit()) {
                    sn.put("hit", s.victim());
                    sn.put("kill", s.kill());
                    sn.put("hx", s.hx()); // full precision: the client compares it with its own view
                    sn.put("hy", s.hy());
                    sn.put("nx", round2(s.nx()));
                    sn.put("ny", round2(s.ny()));
                }
            }
        }
        return bytes(n);
    }

    public static byte[] pong(double clientTime) {
        ObjectNode n = obj("pong");
        n.put("c", clientTime);
        return bytes(n);
    }

    /**
     * Once-a-second server health numbers for the debug overlay. {@code inputsRateLimited} and
     * {@code inputsStale} are server-wide totals of inputs the server refused; each one is a
     * guaranteed client misprediction, so they explain corrections the client sees.
     */
    public static byte[] stats(double tickRate, double tickMsAvg, double tickMsMax, int players,
            long inputsRateLimited, long inputsStale) {
        ObjectNode n = obj("stats");
        n.put("tickRate", round2(tickRate));
        n.put("tickMsAvg", round2(tickMsAvg));
        n.put("tickMsMax", round2(tickMsMax));
        n.put("players", players);
        n.put("inputsRateLimited", inputsRateLimited);
        n.put("inputsStale", inputsStale);
        return bytes(n);
    }

    public static byte[] error(String message) {
        ObjectNode n = obj("error");
        n.put("msg", message);
        return bytes(n);
    }

    private static ObjectNode obj(String type) {
        ObjectNode n = Json.MAPPER.createObjectNode();
        n.put("t", type);
        return n;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static byte[] bytes(ObjectNode n) {
        try {
            return Json.MAPPER.writeValueAsBytes(n);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e); // cannot happen for an ObjectNode
        }
    }
}
