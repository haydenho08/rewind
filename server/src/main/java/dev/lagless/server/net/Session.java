package dev.lagless.server.net;

import dev.lagless.sim.InputCmd;
import dev.lagless.server.game.GameLoop;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import java.util.ArrayList;
import java.util.List;

/**
 * One WebSocket connection.
 *
 * <p>Threading: the fields here are only touched by the connection's Netty event-loop thread
 * (Netty pins every channel to exactly one event loop for its whole life). The game loop
 * thread never reads them; it only uses the Session as an identity key and calls
 * {@link #send}, which is safe from any thread.
 */
public final class Session {
    /**
     * NEW input commands: refill a little above the 30 Hz tick rate to absorb client clock
     * drift. Counted per new command, not per message: with input redundancy each message
     * carries up to 4 commands, and charging per message would let a client send 4 new
     * commands at a time, moving 4x faster (a speed hack).
     */
    static final double INPUT_RATE = 32;
    /** Burst size: absorbs inputs bunched together by jitter (16 inputs ~ 530 ms). */
    static final double INPUT_BURST = 16;
    /** Input MESSAGES, limited separately so a flood of all-repeat messages can't burn CPU. */
    static final double INPUT_MSG_RATE = 32;
    static final double INPUT_MSG_BURST = 16;
    /** Control messages (join, ping): rare, so a tight limit. */
    static final double CONTROL_RATE = 5;
    static final double CONTROL_BURST = 5;
    /** Malformed messages tolerated before we disconnect the client. */
    static final int MAX_VIOLATIONS = 5;

    private final Channel channel;
    final TokenBucket inputLimiter;
    final TokenBucket inputMessageLimiter;
    final TokenBucket controlLimiter;
    /** Highest command seq accepted from this client; anything at or below is a repeat. */
    private int highestSeq;
    int violations;
    boolean joined;
    /**
     * The room this client sits in. Written once on the Netty thread, before the Join event is
     * queued; the queue hand-off makes it visible to the room's game thread.
     */
    private volatile GameLoop room;

    public GameLoop room() {
        return room;
    }

    void setRoom(GameLoop room) {
        this.room = room;
    }

    public Session(Channel channel, long nowNanos) {
        this.channel = channel;
        this.inputLimiter = new TokenBucket(INPUT_RATE, INPUT_BURST, nowNanos);
        this.inputMessageLimiter = new TokenBucket(INPUT_MSG_RATE, INPUT_MSG_BURST, nowNanos);
        this.controlLimiter = new TokenBucket(CONTROL_RATE, CONTROL_BURST, nowNanos);
    }

    /** What {@link #takeNewCommands} kept, and how many new commands it refused. */
    public record NewCommands(List<InputCmd> accepted, int rateLimited) {}

    /**
     * Input redundancy, server side: keeps only commands we haven't seen yet (seq above the
     * highest accepted so far), charging one rate-limit token for each. Repeats are free and
     * dropped here, so the game loop sees each command once. If the bucket runs dry, the rest
     * are refused WITHOUT being marked as seen: their copies in the client's next message can
     * still get in once tokens refill.
     *
     * <p>Event-loop thread only, like the other fields.
     */
    public NewCommands takeNewCommands(List<InputCmd> cmds, long nowNanos) {
        List<InputCmd> accepted = new ArrayList<>(cmds.size());
        int refused = 0;
        for (InputCmd c : cmds) {
            if (c.seq() <= highestSeq) continue; // a repeat (or stale): already have it
            if (refused > 0 || !inputLimiter.tryTake(nowNanos)) {
                refused++;
                continue;
            }
            highestSeq = c.seq();
            accepted.add(c);
        }
        return new NewCommands(accepted, refused);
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

    /**
     * Sends a binary message made of a per-client header and a body that may be shared with
     * other clients. Both arrays are wrapped, not copied.
     */
    public boolean sendBinary(byte[] header, byte[] body, boolean droppable) {
        if (!channel.isActive()) return false;
        if (droppable && !channel.isWritable()) return false;
        channel.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(header, body)));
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
