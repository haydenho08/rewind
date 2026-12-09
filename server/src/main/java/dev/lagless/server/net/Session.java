package dev.lagless.server.net;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;

/**
 * One WebSocket connection.
 *
 * <p>Threading: the fields here are only touched by the connection's Netty event-loop thread
 * (Netty pins every channel to exactly one event loop for its whole life). The game loop
 * thread never reads them; it only uses the Session as an identity key and calls
 * {@link #send}, which is safe from any thread.
 */
public final class Session {
    /** Inputs: refill a little above the 30 Hz tick rate to absorb client clock drift. */
    static final double INPUT_RATE = 32;
    /** Burst size: absorbs inputs bunched together by jitter (16 inputs ~ 530 ms). */
    static final double INPUT_BURST = 16;
    /** Control messages (join, ping): rare, so a tight limit. */
    static final double CONTROL_RATE = 5;
    static final double CONTROL_BURST = 5;
    /** Malformed messages tolerated before we disconnect the client. */
    static final int MAX_VIOLATIONS = 5;

    private final Channel channel;
    final TokenBucket inputLimiter;
    final TokenBucket controlLimiter;
    int violations;
    boolean joined;

    public Session(Channel channel, long nowNanos) {
        this.channel = channel;
        this.inputLimiter = new TokenBucket(INPUT_RATE, INPUT_BURST, nowNanos);
        this.controlLimiter = new TokenBucket(CONTROL_RATE, CONTROL_BURST, nowNanos);
    }

    /**
     * Sends a message. Safe to call from any thread: if we are not on the channel's event
     * loop, Netty queues the write as a task on it and returns immediately, so the game loop
     * never blocks on a socket.
     *
     * @param droppable if true and the socket's outbound buffer is full (slow client, high
     *     water mark reached), drop the message instead of buffering without bound. Snapshots
     *     are droppable because a newer one is coming in 33 ms anyway.
     * @return whether the message was queued for sending
     */
    public boolean send(byte[] json, boolean droppable) {
        if (!channel.isActive()) return false;
        if (droppable && !channel.isWritable()) return false;
        // wrappedBuffer shares the byte[]: one encoded snapshot can go to every client.
        channel.writeAndFlush(new TextWebSocketFrame(Unpooled.wrappedBuffer(json)));
        return true;
    }

    public void close() {
        channel.close();
    }

    public Channel channel() {
        return channel;
    }

    @Override
    public String toString() {
        return "Session[" + channel.remoteAddress() + "]";
    }
}
