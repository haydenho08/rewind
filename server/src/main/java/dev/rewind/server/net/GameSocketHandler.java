package dev.rewind.server.net;

import dev.rewind.server.game.GameEvent;
import dev.rewind.server.game.GameLoop;
import dev.rewind.server.game.RoomManager;
import dev.rewind.server.game.ServerMetrics;
import dev.rewind.server.protocol.ClientMessage;
import dev.rewind.server.protocol.ClientMessageParser;
import dev.rewind.server.protocol.ProtocolException;
import dev.rewind.server.protocol.ServerMessages;
import dev.rewind.server.protocol.InputCodec;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Per-connection handler. Runs on the connection's Netty event-loop thread.
 *
 * <p>Its job: turn frames into validated messages, enforce rate limits, and forward game
 * events to the {@link GameLoop} queue. It never touches game state directly, and it never
 * waits for the game loop. Pings are answered right here, so measured RTT reflects the
 * network, not how long a message waited for the next tick.
 */
public final class GameSocketHandler extends SimpleChannelInboundHandler<WebSocketFrame> {
    private static final Logger log = LoggerFactory.getLogger(GameSocketHandler.class);

    private final RoomManager rooms;
    private final ServerMetrics metrics;
    /** Every open game connection, so shutdown can tell them all it's restarting. */
    private final ChannelGroup clients;
    private Session session;

    public GameSocketHandler(RoomManager rooms, ServerMetrics metrics, ChannelGroup clients) {
        this.rooms = rooms;
        this.metrics = metrics;
        this.clients = clients;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        session = new Session(ctx.channel(), System.nanoTime());
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) {
        metrics.messagesIn.increment();
        // Binary frames carry inputs (30/s); text frames carry rare JSON control messages.
        ClientMessage msg;
        try {
            if (frame instanceof BinaryWebSocketFrame bin) {
                msg = InputCodec.decode(ByteBufUtil.getBytes(bin.content()));
            } else if (frame instanceof TextWebSocketFrame text) {
                msg = ClientMessageParser.parse(text.text());
            } else {
                return; // continuation frames: messages are far below the frame size limit
            }
        } catch (ProtocolException e) {
            violation(e.getMessage());
            return;
        }

        long now = System.nanoTime();
        GameLoop game = session.room();
        switch (msg) {
            case ClientMessage.Input in -> {
                if (!session.joined) {
                    violation("input before join");
                } else if (!session.inputMessageLimiter.tryTake(now)) {
                    metrics.inputsRateLimited.add(in.cmds().size()); // silently drop, don't kick
                } else {
                    if (in.ackTick() > 0) game.submit(new GameEvent.Ack(session, in.ackTick()));
                    Session.NewCommands n = session.takeNewCommands(in.cmds(), now);
                    if (n.rateLimited() > 0) metrics.inputsRateLimited.add(n.rateLimited());
                    for (var cmd : n.accepted()) game.submit(new GameEvent.Input(session, cmd));
                }
            }
            case ClientMessage.Ping p -> {
                if (session.controlLimiter.tryTake(now)) {
                    session.send(ServerMessages.pong(p.clientTime()), false);
                }
            }
            case ClientMessage.Join j -> {
                if (!session.controlLimiter.tryTake(now)) return;
                if (session.joined) {
                    violation("already joined");
                } else {
                    GameLoop room = rooms.reserveSeat(j.room());
                    if (room == null) {
                        session.send(ServerMessages.error(j.room() == 0 ? "server full" : "room full"), false);
                        session.close();
                        return;
                    }
                    session.joined = true;
                    session.setRoom(room);
                    room.submit(new GameEvent.Join(session, j.name()));
                }
            }
        }
    }

    private void violation(String reason) {
        metrics.protocolViolations.increment();
        session.violations++;
        session.send(ServerMessages.error(reason), false);
        if (session.violations >= Session.MAX_VIOLATIONS) {
            log.warn("Disconnecting {}: too many protocol violations (last: {})", session, reason);
            session.close();
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (session.joined) session.room().submit(new GameEvent.Leave(session));
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof WebSocketServerProtocolHandler.HandshakeComplete) {
            clients.add(ctx.channel());
        } else if (evt instanceof IdleStateEvent) {
            log.info("Closing idle connection {}", session);
            ctx.close();
        } else {
            super.userEventTriggered(ctx, evt);
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.warn("Error on {}: {}", session, cause.toString());
        ctx.close();
    }
}
