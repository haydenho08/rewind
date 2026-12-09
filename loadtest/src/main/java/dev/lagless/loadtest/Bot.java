package dev.lagless.loadtest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.lagless.server.protocol.InputCodec;
import dev.lagless.server.protocol.ProtocolException;
import dev.lagless.server.protocol.SnapshotCodec;
import dev.lagless.server.protocol.SnapshotHistory;
import dev.lagless.server.protocol.SnapshotState;
import dev.lagless.server.protocol.SnapshotState.PlayerRecord;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import dev.lagless.sim.SimConfig;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * One headless player: joins a room, walks around, optionally shoots, and behaves like the real
 * client on the wire (binary inputs with the last 3 commands repeated, acks for delta
 * snapshots, a snapshot history to decode them). Unlike the browser it doesn't draw anything,
 * so one machine can run hundreds.
 *
 * <p>Threads: {@link #tick} runs on the load test's 30 Hz sender thread; the listener methods
 * run on the HTTP client's threads (one message at a time per socket). They share only
 * volatile fields and the thread-safe {@link Metrics}.
 */
final class Bot implements WebSocket.Listener {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int REDUNDANT_CMDS = 3;
    private static final double SHOOT_RANGE = 600;

    private final int index;
    private final int requestedRoom;
    private final boolean shoot;
    private final boolean ack;
    private final Metrics metrics;
    private final Random rng;

    private WebSocket ws;
    private CompletableFuture<WebSocket> pendingSend = CompletableFuture.completedFuture(null);

    // Written by the listener thread, read by the sender thread.
    private volatile int myId;
    volatile int room;
    private volatile long newestTick;
    private volatile SnapshotState latest;
    private volatile boolean closed;

    // Listener thread only.
    private final SnapshotHistory history = new SnapshotHistory();
    private final ByteArrayOutputStream partialBinary = new ByteArrayOutputStream();
    private final StringBuilder partialText = new StringBuilder();
    private int lastAck;

    // Sender thread only.
    private int seq;
    private int keys;
    private int keysTicksLeft;
    private int cooldown;
    private final List<InputCmd> recent = new ArrayList<>();
    /** When each recent seq was sent, for input-to-ack latency. Read by the listener: see note. */
    private final long[] sentAt = new long[256];

    Bot(int index, int requestedRoom, boolean shoot, boolean ack, Metrics metrics) {
        this.index = index;
        this.requestedRoom = requestedRoom;
        this.shoot = shoot;
        this.ack = ack;
        this.metrics = metrics;
        this.rng = new Random(index * 7919L + 17);
    }

    CompletableFuture<WebSocket> connect(HttpClient http, URI url) {
        return http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(url, this)
                .thenApply(w -> {
                    ws = w;
                    String join = "{\"t\":\"join\",\"name\":\"lt" + index + "\""
                            + (requestedRoom > 0 ? ",\"room\":" + requestedRoom : "") + "}";
                    w.sendText(join, true);
                    return w;
                });
    }

    boolean joined() {
        return myId != 0;
    }

    boolean closed() {
        return closed;
    }

    /** One input command, called 30 times a second by the sender thread. */
    void tick() {
        if (myId == 0 || closed) return;
        if (!pendingSend.isDone()) { // java.net.http allows one outstanding send per socket
            metrics.sendsSkipped.increment();
            return;
        }
        if (--keysTicksLeft <= 0) { // wander: a new direction every 0.5-2 s
            int[] dirs = {Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT, Keys.UP | Keys.LEFT, Keys.DOWN | Keys.RIGHT, 0};
            keys = dirs[rng.nextInt(dirs.length)];
            keysTicksLeft = 15 + rng.nextInt(45);
        }
        InputCmd cmd = new InputCmd(++seq, keys);
        if (cooldown > 0) cooldown--;
        if (shoot && cooldown == 0) {
            InputCmd shot = aimAtNearest(seq);
            if (shot != null) {
                cmd = shot;
                cooldown = SimConfig.FIRE_COOLDOWN_CMDS;
            }
        }
        List<InputCmd> msg = new ArrayList<>(recent);
        msg.add(cmd);
        recent.add(cmd);
        if (recent.size() > REDUNDANT_CMDS) recent.remove(0);

        byte[] bytes = InputCodec.encode(ack ? newestTick : 0, msg);
        sentAt[cmd.seq() & 255] = System.nanoTime();
        metrics.bytesOut.add(bytes.length);
        pendingSend = ws.sendBinary(ByteBuffer.wrap(bytes), true);
    }

    private InputCmd aimAtNearest(int s) {
        SnapshotState st = latest;
        if (st == null) return null;
        PlayerRecord me = st.players().get(myId);
        if (me == null || !me.alive()) return null;
        PlayerRecord best = null;
        double bestD = SHOOT_RANGE;
        for (PlayerRecord p : st.players().values()) {
            if (p.id() == myId || !p.alive()) continue;
            double d = Math.hypot(p.worldX() - me.worldX(), p.worldY() - me.worldY());
            if (d < bestD) {
                bestD = d;
                best = p;
            }
        }
        if (best == null) return null;
        double aim = (float) Math.atan2(best.worldY() - me.worldY(), best.worldX() - me.worldX());
        return new InputCmd(s, keys | Keys.FIRE, aim, st.tick());
    }

    void close() {
        closed = true;
        if (ws != null) ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").exceptionally(e -> null);
    }

    // ---- WebSocket listener (HTTP client threads) ----

    @Override
    public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
        byte[] chunk = new byte[data.remaining()];
        data.get(chunk);
        partialBinary.writeBytes(chunk);
        if (last) {
            byte[] msg = partialBinary.toByteArray();
            partialBinary.reset();
            onSnapshot(msg);
        }
        w.request(1);
        return null;
    }

    private void onSnapshot(byte[] msg) {
        metrics.bytesIn.add(msg.length);
        try {
            SnapshotCodec.Decoded d = SnapshotCodec.decode(msg, history::get);
            if (d == null) {
                metrics.undecodable.increment();
                return;
            }
            history.record(d.state());
            metrics.snapshots.increment();
            metrics.snapshotBytes.add(msg.length);
            if (d.baselineTick() == 0) metrics.fullSnapshots.increment();
            if (d.tick() > newestTick) {
                newestTick = d.tick();
                latest = d.state();
            }
            // Input-to-ack latency: from sending a command to seeing it applied in a snapshot.
            // (sentAt is written by the sender thread; a slightly stale read only affects one
            // sample, and the volatile newestTick write above orders it well enough for stats.)
            long now = System.nanoTime();
            for (int s = Math.max(lastAck + 1, d.ack() - 200); s <= d.ack(); s++) {
                long sent = sentAt[s & 255];
                if (sent != 0) metrics.ackLatency.record(now - sent);
            }
            lastAck = Math.max(lastAck, d.ack());
        } catch (ProtocolException e) {
            metrics.errors.increment();
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
        partialText.append(data);
        if (last) {
            String text = partialText.toString();
            partialText.setLength(0);
            metrics.bytesIn.add(text.length());
            try {
                JsonNode m = JSON.readTree(text);
                switch (m.get("t").asText()) {
                    case "welcome" -> {
                        room = m.get("room").asInt();
                        myId = m.get("id").asInt();
                        metrics.joined(this);
                    }
                    case "stats" -> metrics.serverStats(this, m);
                    case "error" -> {
                        metrics.errors.increment();
                        System.err.println("lt" + index + ": server error: " + m.get("msg").asText());
                    }
                    default -> { }
                }
            } catch (Exception e) {
                metrics.errors.increment();
            }
        }
        w.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket w, int statusCode, String reason) {
        if (!closed) {
            metrics.disconnects.increment();
            System.err.println("lt" + index + " disconnected: " + statusCode + " " + reason);
        }
        closed = true;
        return null;
    }

    @Override
    public void onError(WebSocket w, Throwable error) {
        if (!closed) metrics.disconnects.increment();
        closed = true;
    }
}
