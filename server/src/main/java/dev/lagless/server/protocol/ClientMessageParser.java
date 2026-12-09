package dev.lagless.server.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import dev.lagless.sim.SimConfig;
import java.util.ArrayList;
import java.util.List;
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
            case "input" -> parseInput(root);
            case "ping" -> parsePing(root);
            case "join" -> parseJoin(root);
            default -> throw new ProtocolException("unknown message type");
        };
    }

    private static ClientMessage parseInput(JsonNode root) throws ProtocolException {
        JsonNode arr = root.get("cmds");
        if (arr == null || !arr.isArray()) throw new ProtocolException("input needs an array 'cmds'");
        if (arr.isEmpty() || arr.size() > MAX_CMDS_PER_INPUT) {
            throw new ProtocolException("'cmds' must hold 1-" + MAX_CMDS_PER_INPUT + " commands");
        }
        List<InputCmd> cmds = new ArrayList<>(arr.size());
        for (JsonNode c : arr) {
            if (!c.isObject()) throw new ProtocolException("each command must be an object");
            InputCmd cmd = parseCommand(c);
            if (!cmds.isEmpty() && cmd.seq() <= cmds.get(cmds.size() - 1).seq()) {
                throw new ProtocolException("command seqs must strictly increase");
            }
            cmds.add(cmd);
        }
        return new ClientMessage.Input(cmds);
    }

    private static InputCmd parseCommand(JsonNode root) throws ProtocolException {
        int seq = requireInt(root, "seq");
        int keys = requireInt(root, "keys");
        if (seq < 1) throw new ProtocolException("seq must be >= 1");
        if (!Keys.isValid(keys)) throw new ProtocolException("invalid keys bitmask");
        if (!Keys.has(keys, Keys.FIRE)) return new InputCmd(seq, keys);

        // Firing: 'aim' is required, 'view' (lag compensation) optional. Ranges are checked
        // here; the game loop additionally clamps 'view' to its rewind window.
        double aim = requireNumber(root, "aim");
        if (aim < -Math.PI || aim > Math.PI) throw new ProtocolException("'aim' must be in [-pi, pi]");
        double view = Double.NaN;
        if (root.has("view")) {
            view = requireNumber(root, "view");
            if (view < 0) throw new ProtocolException("'view' must be >= 0");
        }
        return new InputCmd(seq, keys, aim, view);
    }

    /** Requires a finite JSON number (integer or decimal). */
    private static double requireNumber(JsonNode root, String field) throws ProtocolException {
        JsonNode v = root.get(field);
        if (v == null || !v.isNumber() || !Double.isFinite(v.asDouble())) {
            throw new ProtocolException("'" + field + "' must be a finite number");
        }
        return v.asDouble();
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
        return new ClientMessage.Join(name);
    }

    /** Requires a JSON integer that fits in an int: rejects 1.5, "1", true, 1e10, etc. */
    private static int requireInt(JsonNode root, String field) throws ProtocolException {
        JsonNode v = root.get(field);
        if (v == null || !v.isInt()) throw new ProtocolException("'" + field + "' must be an integer");
        return v.intValue();
    }
}
