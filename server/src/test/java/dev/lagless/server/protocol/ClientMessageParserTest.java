package dev.lagless.server.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class ClientMessageParserTest {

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
        // input is binary since Stage 5: as JSON it's an unknown type
        "{\"t\":\"input\",\"cmds\":[{\"seq\":1,\"keys\":0}]}",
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
