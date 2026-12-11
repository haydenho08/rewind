package dev.rewind.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewind.server.game.GameLoopGroup;
import dev.rewind.server.game.RoomManager;
import dev.rewind.server.net.StaticFiles;
import dev.rewind.server.game.ServerMetrics;
import dev.rewind.server.net.GameServer;
import dev.rewind.server.protocol.InputCodec;
import dev.rewind.server.protocol.Json;
import dev.rewind.sim.InputCmd;
import dev.rewind.sim.Keys;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.junit.jupiter.api.io.TempDir;

/** Boots the real server (Netty + game-loop thread) and talks to it over a real WebSocket. */
class ServerEndToEndTest {
    /** Small rooms so the tests can fill one. */
    private static final int CAPACITY = 2;
    private GameLoopGroup group;
    private GameServer server;
    private int port;

    @BeforeEach
    void start() throws Exception {
        ServerMetrics metrics = new ServerMetrics();
        group = new GameLoopGroup(2);
        group.start();
        server = new GameServer(new RoomManager(group, metrics, CAPACITY), metrics);
        port = server.start(0);
    }

    @AfterEach
    void stop() throws Exception {
        server.stop();
        group.stop();
    }

    /** Minimal client: collects every incoming message as JSON (binary snapshots decoded). */
    private static final class TestClient implements WebSocket.Listener {
        final BlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
        private final StringBuilder partial = new StringBuilder();
        private final ByteArrayOutputStream partialBinary = new ByteArrayOutputStream();
        private final TestFrames frames = new TestFrames();
        WebSocket ws;
        /** The close code the server sent, once it closes the connection. */
        final java.util.concurrent.CompletableFuture<Integer> closeCode = new java.util.concurrent.CompletableFuture<>();

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closeCode.complete(statusCode);
            return null;
        }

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
            // Acks like a real client, so this test runs on delta snapshots end to end.
            ws.sendBinary(ByteBuffer.wrap(InputCodec.encode(frames.newestTick, List.of(cmd))), true).join();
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
        JsonNode snap = c.await(m -> type("snapshot").test(m) && m.get("ack").asInt() == 10);
        assertTrue(snap.get("baseline").asLong() > 0, "server is sending deltas against our acks");
        JsonNode me = snap.get("players").get(0);
        assertEquals(id, me.get("id").asInt());
        assertTrue(me.get("x").asDouble() > x0, "player moved right");
    }

    @Test
    void shutdownTellsPlayersTheServerIsRestarting() throws Exception {
        TestClient c = connect();
        c.send("{\"t\":\"join\",\"name\":\"e2e\"}");
        c.await(type("welcome"));
        server.stop();
        // 1012 "Service Restart": the client reconnects instead of showing a dead screen.
        assertEquals(GameServer.CLOSE_SERVICE_RESTART, c.closeCode.get(5, TimeUnit.SECONDS));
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
    void aFullRoomOverflowsIntoTheNextOne() throws Exception {
        TestClient a = connect();
        TestClient b = connect();
        TestClient c = connect();
        a.send("{\"t\":\"join\",\"name\":\"a\"}");
        assertEquals(1, a.await(type("welcome")).get("room").asInt());
        b.send("{\"t\":\"join\",\"name\":\"b\"}");
        assertEquals(1, b.await(type("welcome")).get("room").asInt());
        c.send("{\"t\":\"join\",\"name\":\"c\"}");
        assertEquals(2, c.await(type("welcome")).get("room").asInt(), "room 1 holds " + CAPACITY);
        // Rooms are separate worlds: c is alone.
        JsonNode snap = c.await(type("snapshot"));
        assertEquals(1, snap.get("players").size());
        assertEquals("c", snap.get("players").get(0).get("name").asText());
    }

    @Test
    void askingForAFullRoomIsRefusedUntilSomeoneLeaves() throws Exception {
        TestClient a = connect();
        TestClient b = connect();
        a.send("{\"t\":\"join\",\"name\":\"a\",\"room\":5}");
        b.send("{\"t\":\"join\",\"name\":\"b\",\"room\":5}");
        a.await(m -> type("snapshot").test(m) && m.get("players").size() == 2);

        TestClient c = connect();
        c.send("{\"t\":\"join\",\"name\":\"c\",\"room\":5}");
        assertEquals("room full", c.await(type("error")).get("msg").asText());

        b.ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
        a.await(m -> type("snapshot").test(m) && m.get("players").size() == 1); // seat given back
        TestClient d = connect();
        d.send("{\"t\":\"join\",\"name\":\"d\",\"room\":5}");
        assertEquals(5, d.await(type("welcome")).get("room").asInt());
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

    @Test
    void servesTheBuiltClientAndNothingElse(@TempDir Path dist) throws Exception {
        Files.writeString(dist.resolve("index.html"), "<h1>Rewind</h1>");
        ServerMetrics metrics = new ServerMetrics();
        GameServer web = new GameServer(new RoomManager(group, metrics, CAPACITY), metrics, StaticFiles.load(dist));
        int webPort = web.start(0);
        try {
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> index = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + webPort + "/")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, index.statusCode());
            assertEquals("<h1>Rewind</h1>", index.body());
            assertEquals("text/html; charset=utf-8", index.headers().firstValue("content-type").orElse(""));

            HttpResponse<String> evil = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + webPort + "/%2e%2e/build.gradle.kts")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, evil.statusCode());

            HttpResponse<String> post = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + webPort + "/"))
                    .POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(405, post.statusCode());
        } finally {
            web.stop();
        }
    }
}
