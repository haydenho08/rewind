package dev.lagless.server.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.lagless.sim.SimConfig;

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
        n.put("positionScale", SimConfig.POSITION_SCALE);
        return bytes(n);
    }

    // Snapshots are binary since Stage 5: see SnapshotCodec.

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
