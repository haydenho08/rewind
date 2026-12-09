package dev.lagless.server;

import dev.lagless.server.game.GameLoop;
import dev.lagless.server.game.ServerMetrics;
import dev.lagless.server.net.GameServer;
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
        ServerMessages.stats(0, 0, 0, 0, 0, 0);
        SnapshotCodec.body(SnapshotState.capture(new World()), null, java.util.List.of());

        ServerMetrics metrics = new ServerMetrics();
        GameLoop game = new GameLoop(metrics);
        Thread gameThread = new Thread(game, "game-loop");

        GameServer server = new GameServer(game, metrics);
        int bound = server.start(port);
        // Start ticking only once Netty has booted; otherwise the loop's first ticks compete
        // with class loading and immediately fall behind schedule.
        gameThread.start();
        log.info("LagLess server on ws://localhost:{}{} at {} ticks/s", bound, GameServer.WS_PATH, SimConfig.TICK_RATE);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down");
            server.stop();
            game.stop();
        }, "shutdown"));
        gameThread.join();
    }
}
