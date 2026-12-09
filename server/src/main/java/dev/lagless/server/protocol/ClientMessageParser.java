package dev.lagless.server.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import dev.lagless.server.game.RoomManager;
import dev.lagless.sim.SimConfig;
import java.util.regex.Pattern;

/**
 * Turns raw text from the network into a validated {@link ClientMessage}.
 *
 * <p>"Never trust the client": every field is type-checked and range-checked here, and
 * anything unexpected is rejected with a {@link ProtocolException}. See docs/protocol.md.
 */
public final class ClientMessageParser {
    private ClientMessageParser() {}

    /** Hard cap on message size, checked before parsing (the WebSocket layer also caps frames). */
    public static final int MAX_MESSAGE_CHARS = 512;

    /** Commands per input message: the new one plus up to 3 recent ones repeated. */
    public static final int MAX_CMDS_PER_INPUT = 4;

    // Stage 5: "input" is a binary message now (see InputCodec). Text frames carry only the
    // rare control messages, so a JSON "input" is rejected as an unknown type.

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _\\-]{1," + SimConfig.MAX_NAME_LENGTH + "}");

    public static ClientMessage parse(String text) throws ProtocolException {
        if (text.length() > MAX_MESSAGE_CHARS) throw new ProtocolException("message too large");

        JsonNode root;
        try {
            root = Json.MAPPER.readTree(text);
        } catch (JsonProcessingException e) {
            throw new ProtocolException("malformed JSON");
        }
        if (root == null || !root.isObject()) throw new ProtocolException("expected a JSON object");

        JsonNode type = root.get("t");
        if (type == null || !type.isTextual()) throw new ProtocolException("missing message type 't'");

        return switch (type.asText()) {
            case "ping" -> parsePing(root);
            case "join" -> parseJoin(root);
            default -> throw new ProtocolException("unknown message type");
        };
    }

    private static ClientMessage parsePing(JsonNode root) throws ProtocolException {
        JsonNode c = root.get("c");
        if (c == null || !c.isNumber() || !Double.isFinite(c.asDouble())) {
            throw new ProtocolException("ping needs a finite number 'c'");
        }
        return new ClientMessage.Ping(c.asDouble());
    }

    private static ClientMessage parseJoin(JsonNode root) throws ProtocolException {
        JsonNode n = root.get("name");
        if (n == null || !n.isTextual()) throw new ProtocolException("join needs a string 'name'");
        String name = n.asText().trim();
        if (!NAME.matcher(name).matches()) {
            throw new ProtocolException("name must be 1-" + SimConfig.MAX_NAME_LENGTH
                    + " chars of letters, digits, space, _ or -");
        }
        JsonNode r = root.get("room");
        int room = 0;
        if (r != null) {
            if (!r.isInt() || r.asInt() < 1 || r.asInt() > RoomManager.MAX_ROOMS) {
                throw new ProtocolException("room must be an integer 1-" + RoomManager.MAX_ROOMS);
            }
            room = r.asInt();
        }
        return new ClientMessage.Join(name, room);
    }
}
