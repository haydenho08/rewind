package dev.lagless.server;

import dev.lagless.server.game.GameLoopGroup;
import dev.lagless.server.game.RoomManager;
import dev.lagless.server.game.ServerMetrics;
import dev.lagless.server.net.GameServer;
import dev.lagless.server.net.StaticFiles;
import java.nio.file.Path;
import dev.lagless.server.protocol.ServerMessages;
import dev.lagless.server.protocol.SnapshotCodec;
import dev.lagless.server.protocol.SnapshotState;
import dev.lagless.sim.SimConfig;
import dev.lagless.sim.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private static final Logger log = LoggerFactory.getLogger(Main.class);

    private Main() {}

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));

        // Warm up: load and initialise Jackson + message classes now, not on the game thread
        // in the middle of a tick (first use costs ~200 ms of class loading).
        ServerMessages.stats(0, 0, 0, 0, 0, 0, 0, 0, 0);
        SnapshotCodec.body(SnapshotState.capture(new World()), null, java.util.List.of());

        // Game threads: by default half the cores, leaving the rest for Netty's I/O threads.
        int cores = Runtime.getRuntime().availableProcessors();
        int gameThreads = intEnv("LAGLESS_GAME_THREADS", Math.max(1, cores / 2));
        int capacity = intEnv("LAGLESS_ROOM_CAPACITY", RoomManager.DEFAULT_CAPACITY);

        ServerMetrics metrics = new ServerMetrics();
        ServerMetrics.startCpuSampler();
        GameLoopGroup group = new GameLoopGroup(gameThreads);
        RoomManager rooms = new RoomManager(group, metrics, capacity);

        // Stage 6: in production the same process serves the built client (client/dist).
        String staticDir = System.getenv("LAGLESS_STATIC_DIR");
        StaticFiles files = staticDir == null || staticDir.isBlank() ? StaticFiles.none() : StaticFiles.load(Path.of(staticDir));
        if (files.size() > 0) log.info("Serving {} client files from {}", files.size(), staticDir);

        GameServer server = new GameServer(rooms, metrics, files);
        int bound = server.start(port);
        // Start ticking only once Netty has booted; otherwise the loops' first ticks compete
        // with class loading and immediately fall behind schedule.
        group.start();
        log.info("LagLess server on ws://localhost:{}{} at {} ticks/s: {} game threads, rooms of {}",
                bound, GameServer.WS_PATH, SimConfig.TICK_RATE, gameThreads, capacity);

        // The game threads are non-daemon, so the JVM keeps running after main() returns.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down");
            server.stop();
            try {
                group.stop();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "shutdown"));
    }

    private static int intEnv(String name, int fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : Integer.parseInt(v.trim());
    }
}
