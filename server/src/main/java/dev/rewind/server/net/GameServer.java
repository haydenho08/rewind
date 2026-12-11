package dev.rewind.server.net;

import dev.rewind.server.game.GameLoop;
import dev.rewind.server.game.RoomManager;
import dev.rewind.server.game.ServerMetrics;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateHandler;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/**
 * Netty WebSocket server. Two event-loop groups:
 * <ul>
 *   <li><b>boss</b> (1 thread): accepts new TCP connections.
 *   <li><b>workers</b> (default 2 x CPU cores): each connection is assigned to one worker
 *       thread for life, which does all its reads, decoding, handler logic and writes.
 * </ul>
 * Neither group ever runs game logic; that is the {@link GameLoop} thread's job.
 */
public final class GameServer {
    public static final String WS_PATH = "/ws";
    /**
     * WebSocket close code "Service Restart" (RFC 6455 registry): sent to every player when the
     * server shuts down, so clients say "server updating" and reconnect instead of showing an
     * unexplained disconnect. On a rolling deploy the new instance is already up by then.
     */
    public static final int CLOSE_SERVICE_RESTART = 1012;
    /** Max WebSocket frame payload; client messages are tiny, so anything bigger is hostile. */
    static final int MAX_FRAME_BYTES = 1024;
    /** Disconnect clients that send nothing for this long (the client pings every second). */
    static final int READ_IDLE_SECONDS = 15;

    private final RoomManager rooms;
    private final ServerMetrics metrics;
    private final StaticFiles files;
    private final EventLoopGroup boss = new NioEventLoopGroup(1);
    private final EventLoopGroup workers = new NioEventLoopGroup();
    private Channel serverChannel;
    /** Open game connections (after the WebSocket handshake); closed channels drop out on their own. */
    private final ChannelGroup clients = new DefaultChannelGroup("websockets", GlobalEventExecutor.INSTANCE);

    public GameServer(RoomManager rooms, ServerMetrics metrics) {
        this(rooms, metrics, StaticFiles.none());
    }

    /** @param files the built client to serve over plain HTTP (Stage 6), or {@link StaticFiles#none()} */
    public GameServer(RoomManager rooms, ServerMetrics metrics, StaticFiles files) {
        this.files = files;
        this.rooms = rooms;
        this.metrics = metrics;
    }

    /** Binds and returns the actual port (pass 0 to pick a free one, e.g. in tests). */
    public int start(int port) throws InterruptedException {
        ServerBootstrap b = new ServerBootstrap()
                .group(boss, workers)
                .channel(NioServerSocketChannel.class)
                // Disable Nagle's algorithm: send small packets immediately instead of
                // batching them for up to ~40 ms. Essential for a real-time game.
                .childOption(ChannelOption.TCP_NODELAY, true)
                // Outbound buffer limits: above 64 KB queued, isWritable() turns false and we
                // stop sending snapshots to that (slow) client until it drains below 32 KB.
                .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(32 * 1024, 64 * 1024))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ChannelPipeline p = ch.pipeline();
                        p.addLast(new IdleStateHandler(READ_IDLE_SECONDS, 0, 0, TimeUnit.SECONDS));
                        p.addLast(new HttpServerCodec());
                        p.addLast(new HttpObjectAggregator(8 * 1024));
                        p.addLast(new WebSocketServerProtocolHandler(WebSocketServerProtocolConfig.newBuilder()
                                .websocketPath(WS_PATH)
                                .maxFramePayloadLength(MAX_FRAME_BYTES)
                                .allowExtensions(false)
                                .build()));
                        p.addLast(new HttpFallbackHandler(files));
                        p.addLast(new GameSocketHandler(rooms, metrics, clients));
                    }
                });
        serverChannel = b.bind(port).sync().channel();
        return ((InetSocketAddress) serverChannel.localAddress()).getPort();
    }

    /**
     * Graceful shutdown (also safe to call twice): stop accepting, tell every player we're
     * restarting, give the close frames a moment to go out, then close everything.
     */
    public void stop() {
        if (serverChannel != null) serverChannel.close().syncUninterruptibly();
        clients.writeAndFlush(new CloseWebSocketFrame(CLOSE_SERVICE_RESTART, "server restarting"))
                .awaitUninterruptibly(1, TimeUnit.SECONDS);
        clients.close().awaitUninterruptibly(1, TimeUnit.SECONDS);
        workers.shutdownGracefully();
        boss.shutdownGracefully();
    }
}
