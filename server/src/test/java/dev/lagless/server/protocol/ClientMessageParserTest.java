package dev.lagless.server.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.sim.Keys;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class ClientMessageParserTest {

    @Test
    void parsesValidInput() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Input.class,
                ClientMessageParser.parse("{\"t\":\"input\",\"cmds\":[{\"seq\":7,\"keys\":9}]}"));
        assertEquals(7, msg.cmds().get(0).seq());
        assertEquals(Keys.UP | Keys.RIGHT, msg.cmds().get(0).keys());
    }

    @Test
    void parsesAShotWithAimAndViewTick() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Input.class,
                ClientMessageParser.parse("{\"t\":\"input\",\"cmds\":[{\"seq\":3,\"keys\":17,\"aim\":-1.25,\"view\":812.4}]}"));
        assertTrue(msg.cmds().get(0).fires());
        assertEquals(-1.25, msg.cmds().get(0).aim());
        assertEquals(812.4, msg.cmds().get(0).viewTick());
    }

    @Test
    void aShotWithoutViewTickIsNotLagCompensated() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Input.class,
                ClientMessageParser.parse("{\"t\":\"input\",\"cmds\":[{\"seq\":3,\"keys\":16,\"aim\":0}]}"));
        assertTrue(msg.cmds().get(0).fires());
        assertFalse(msg.cmds().get(0).hasViewTick());
    }

    @Test
    void parsesRedundantCommandsOldestFirst() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Input.class, ClientMessageParser.parse(
                "{\"t\":\"input\",\"cmds\":[{\"seq\":5,\"keys\":1},{\"seq\":6,\"keys\":2},"
                + "{\"seq\":7,\"keys\":17,\"aim\":3.14159,\"view\":1234.56}]}"));
        assertEquals(3, msg.cmds().size());
        assertEquals(5, msg.cmds().get(0).seq());
        assertTrue(msg.cmds().get(2).fires());
    }

    @Test
    void fourRedundantShotsFitInTheSizeLimit() throws Exception {
        // Worst case honest message: 4 commands, all firing, with full-precision numbers.
        StringBuilder sb = new StringBuilder("{\"t\":\"input\",\"cmds\":[");
        for (int i = 0; i < 4; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"seq\":").append(2147483000 + i)
                    .append(",\"keys\":31,\"aim\":-3.141592653589793,\"view\":123456789.12345679}");
        }
        String text = sb.append("]}").toString();
        assertTrue(text.length() <= ClientMessageParser.MAX_MESSAGE_CHARS, text.length() + " chars");
        assertEquals(4, assertInstanceOf(ClientMessage.Input.class, ClientMessageParser.parse(text)).cmds().size());
    }

    @Test
    void parsesValidJoinAndTrimsName() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Join.class,
                ClientMessageParser.parse("{\"t\":\"join\",\"name\":\"  Hayden_1 \"}"));
        assertEquals("Hayden_1", msg.name());
    }

    @Test
    void parsesPing() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Ping.class,
                ClientMessageParser.parse("{\"t\":\"ping\",\"c\":12345.5}"));
        assertEquals(12345.5, msg.clientTime());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "not json",
        "[1,2,3]",
        "42",
        "{}",
        "{\"t\":5}",
        "{\"t\":\"teleport\",\"x\":0}",
        // input: wrong types / ranges
        "{\"t\":\"input\",\"cmds\":[{\"keys\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":0,\"keys\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":-3,\"keys\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1.5,\"keys\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":\"1\",\"keys\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":99999999999,\"keys\":1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":-1}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":true}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":32}]}",
        // firing: aim required and in range, view a non-negative number
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":4}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":-3.2}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":\"left\"}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":null}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":0,\"view\":-5}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":0,\"view\":\"100\"}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":16,\"aim\":0,\"view\":1e999}]}",
        // input: the cmds array itself
        "{\"t\":\"input\",\"seq\":7,\"keys\":9}",
        "{\"t\":\"input\",\"cmds\":[]}",
        "{\"t\":\"input\",\"cmds\":{\"seq\":1,\"keys\":0}}",
        "{\"t\":\"input\",\"cmds\":[5]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":0},{\"seq\":2,\"keys\":0},{\"seq\":3,\"keys\":0},{\"seq\":4,\"keys\":0},{\"seq\":5,\"keys\":0}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":2,\"keys\":0},{\"seq\":2,\"keys\":0}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":3,\"keys\":0},{\"seq\":2,\"keys\":0}]}",
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":0},{\"seq\":2,\"keys\":64}]}",
        // join: bad names
        "{\"t\":\"join\"}",
        "{\"t\":\"join\",\"name\":\"\"}",
        "{\"t\":\"join\",\"name\":\"   \"}",
        "{\"t\":\"join\",\"name\":\"<script>alert(1)</script>\"}",
        "{\"t\":\"join\",\"name\":\"ThisNameIsWayTooLongForTheGame\"}",
        "{\"t\":\"join\",\"name\":42}",
        // ping
        "{\"t\":\"ping\"}",
        "{\"t\":\"ping\",\"c\":\"now\"}",
        // hostile structure
        "{\"t\":\"input\",\"seq\":{\"a\":{\"b\":{\"c\":{\"d\":1}}}},\"keys\":1}",
    })
    void rejectsInvalidMessages(String text) {
        assertThrows(ProtocolException.class, () -> ClientMessageParser.parse(text));
    }

    @Test
    void rejectsOversizedMessageBeforeParsing() {
        String huge = "{\"t\":\"join\",\"name\":\"" + "a".repeat(1000) + "\"}";
        assertThrows(ProtocolException.class, () -> ClientMessageParser.parse(huge));
    }
}
