package dev.lagless.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.lagless.server.game.GameLoop;
import dev.lagless.server.game.ServerMetrics;
import dev.lagless.server.net.GameServer;
import dev.lagless.server.protocol.InputCodec;
import dev.lagless.server.protocol.Json;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Boots the real server (Netty + game-loop thread) and talks to it over a real WebSocket. */
class ServerEndToEndTest {
    private GameLoop game;
    private GameServer server;
    private Thread gameThread;
    private int port;

    @BeforeEach
    void start() throws Exception {
        ServerMetrics metrics = new ServerMetrics();
        game = new GameLoop(metrics);
        gameThread = new Thread(game, "game-loop-test");
        gameThread.start();
        server = new GameServer(game, metrics);
        port = server.start(0);
    }

    @AfterEach
    void stop() throws Exception {
        server.stop();
        game.stop();
        gameThread.join(2000);
    }

    /** Minimal client: collects every incoming message as JSON (binary snapshots decoded). */
    private static final class TestClient implements WebSocket.Listener {
        final BlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
        private final StringBuilder partial = new StringBuilder();
        private final ByteArrayOutputStream partialBinary = new ByteArrayOutputStream();
        private final TestFrames frames = new TestFrames();
        WebSocket ws;

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            partialBinary.writeBytes(chunk);
            if (last) {
                try {
                    inbox.add(frames.snapshot(partialBinary.toByteArray()));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                partialBinary.reset();
            }
            webSocket.request(1);
            return null;
        }

        void sendInput(InputCmd cmd) {
            ws.sendBinary(ByteBuffer.wrap(InputCodec.encode(0, List.of(cmd))), true).join();
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                try {
                    inbox.add(Json.MAPPER.readTree(partial.toString()));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        void send(String json) {
            ws.sendText(json, true).join();
        }

        JsonNode await(Predicate<JsonNode> match) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                JsonNode m = inbox.poll(100, TimeUnit.MILLISECONDS);
                if (m != null && match.test(m)) return m;
            }
            throw new AssertionError("timed out waiting for message");
        }
    }

    private TestClient connect() {
        TestClient c = new TestClient();
        c.ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://localhost:" + port + GameServer.WS_PATH), c)
                .join();
        return c;
    }

    private static Predicate<JsonNode> type(String t) {
        return m -> m.get("t").asText().equals(t);
    }

    @Test
    void joinMoveAndSeeTheResult() throws Exception {
        TestClient c = connect();
        c.send("{\"t\":\"join\",\"name\":\"e2e\"}");
        int id = c.await(type("welcome")).get("id").asInt();
        double x0 = c.await(type("snapshot")).get("players").get(0).get("x").asDouble();

        for (int seq = 1; seq <= 10; seq++) {
            c.sendInput(new InputCmd(seq, Keys.RIGHT));
        }
        JsonNode me = c.await(m -> type("snapshot").test(m)
                && m.get("ack").asInt() == 10).get("players").get(0);
        assertEquals(id, me.get("id").asInt());
        assertTrue(me.get("x").asDouble() > x0, "player moved right");
    }

    @Test
    void pingIsEchoed() throws Exception {
        TestClient c = connect();
        c.send("{\"t\":\"ping\",\"c\":123.25}");
        assertEquals(123.25, c.await(type("pong")).get("c").asDouble());
    }

    @Test
    void twoPlayersSeeEachOther() throws Exception {
        TestClient a = connect();
        TestClient b = connect();
        a.send("{\"t\":\"join\",\"name\":\"a\"}");
        b.send("{\"t\":\"join\",\"name\":\"b\"}");
        a.await(m -> type("snapshot").test(m) && m.get("players").size() == 2);
        b.ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
        a.await(m -> type("snapshot").test(m) && m.get("players").size() == 1);
    }

    @Test
    void repeatedGarbageGetsDisconnected() throws Exception {
        TestClient c = connect();
        for (int i = 0; i < 5; i++) c.send("{\"t\":\"input\",\"seq\":\"nope\"}");
        c.await(type("error"));
        // After 5 violations the server closes the socket; further sends fail.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!c.ws.isInputClosed() && System.nanoTime() < deadline) Thread.sleep(50);
        assertTrue(c.ws.isInputClosed(), "server closed the connection");
    }

    @Test
    void healthEndpointResponds() throws Exception {
        HttpResponse<String> res = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode());
        assertEquals("ok", res.body());
    }
}
