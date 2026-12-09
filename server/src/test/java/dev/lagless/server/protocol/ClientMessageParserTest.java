package dev.lagless.server.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.lagless.sim.Keys;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class ClientMessageParserTest {

    @Test
    void parsesValidInput() throws Exception {
        var msg = assertInstanceOf(ClientMessage.Input.class,
                ClientMessageParser.parse("{\"t\":\"input\",\"seq\":7,\"keys\":9}"));
        assertEquals(7, msg.cmd().seq());
        assertEquals(Keys.UP | Keys.RIGHT, msg.cmd().keys());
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
        "{\"t\":\"input\",\"keys\":1}",
        "{\"t\":\"input\",\"seq\":1}",
        "{\"t\":\"input\",\"seq\":0,\"keys\":1}",
        "{\"t\":\"input\",\"seq\":-3,\"keys\":1}",
        "{\"t\":\"input\",\"seq\":1.5,\"keys\":1}",
        "{\"t\":\"input\",\"seq\":\"1\",\"keys\":1}",
        "{\"t\":\"input\",\"seq\":99999999999,\"keys\":1}",
        "{\"t\":\"input\",\"seq\":1,\"keys\":16}",
        "{\"t\":\"input\",\"seq\":1,\"keys\":-1}",
        "{\"t\":\"input\",\"seq\":1,\"keys\":true}",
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
