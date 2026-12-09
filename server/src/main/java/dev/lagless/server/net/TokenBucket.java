package dev.lagless.server.net;

/**
 * Token-bucket rate limiter.
 *
 * <p>The bucket holds up to {@code capacity} tokens and refills at {@code ratePerSecond}.
 * Every message costs one token; with no token left the message is dropped. The capacity
 * allows short bursts (network jitter makes inputs arrive in clumps), while the refill rate
 * caps the long-run average. Because one input = one tick of movement, a refill rate close
 * to the tick rate also caps how fast a cheating client can move.
 *
 * <p>Pure: time is passed in, so tests don't need to sleep. Not thread-safe; each instance
 * belongs to one connection, and a Netty channel is always served by the same event-loop
 * thread, so no locking is needed.
 */
public final class TokenBucket {
    private final double capacity;
    private final double tokensPerNano;
    private double tokens;
    private long lastRefillNanos;

    public TokenBucket(double ratePerSecond, double capacity, long nowNanos) {
        if (ratePerSecond <= 0 || capacity < 1) throw new IllegalArgumentException();
        this.capacity = capacity;
        this.tokensPerNano = ratePerSecond / 1_000_000_000.0;
        this.tokens = capacity;
        this.lastRefillNanos = nowNanos;
    }

    /** Takes one token if available. */
    public boolean tryTake(long nowNanos) {
        long elapsed = nowNanos - lastRefillNanos;
        if (elapsed > 0) {
            tokens = Math.min(capacity, tokens + elapsed * tokensPerNano);
            lastRefillNanos = nowNanos;
        }
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }
}
