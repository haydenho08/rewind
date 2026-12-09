package dev.lagless.server;

import dev.lagless.server.game.GameLoop;
import dev.lagless.server.game.ServerMetrics;
import dev.lagless.server.net.GameServer;
import dev.lagless.sim.SimConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private static final Logger log = LoggerFactory.getLogger(Main.class);

    private Main() {}

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));

        ServerMetrics metrics = new ServerMetrics();
        GameLoop game = new GameLoop(metrics);
        Thread gameThread = new Thread(game, "game-loop");
        gameThread.start();

        GameServer server = new GameServer(game, metrics);
        int bound = server.start(port);
        log.info("LagLess server on ws://localhost:{}{} at {} ticks/s", bound, GameServer.WS_PATH, SimConfig.TICK_RATE);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down");
            server.stop();
            game.stop();
        }, "shutdown"));
        gameThread.join();
    }
}
