package dev.lagless.server.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TokenBucketTest {
    private static final long SECOND = 1_000_000_000L;

    @Test
    void allowsBurstUpToCapacityThenBlocks() {
        TokenBucket b = new TokenBucket(10, 5, 0);
        for (int i = 0; i < 5; i++) assertTrue(b.tryTake(0), "token " + i);
        assertFalse(b.tryTake(0));
    }

    @Test
    void refillsAtConfiguredRate() {
        TokenBucket b = new TokenBucket(10, 5, 0);
        for (int i = 0; i < 5; i++) b.tryTake(0);
        assertFalse(b.tryTake(SECOND / 20)); // 0.5 tokens refilled: not enough
        assertTrue(b.tryTake(SECOND / 10));  // 1 token refilled
        assertFalse(b.tryTake(SECOND / 10));
    }

    @Test
    void neverExceedsCapacityAfterLongIdle() {
        TokenBucket b = new TokenBucket(10, 5, 0);
        int taken = 0;
        while (b.tryTake(100 * SECOND)) taken++;
        assertEquals(5, taken);
    }

    @Test
    void longRunAverageIsCappedAtRate() {
        // A client spamming 1000 msgs/sec for 10 s gets at most rate*10 + capacity through.
        TokenBucket b = new TokenBucket(32, 16, 0);
        int allowed = 0;
        for (long t = 0; t < 10 * SECOND; t += SECOND / 1000) {
            if (b.tryTake(t)) allowed++;
        }
        assertTrue(allowed <= 32 * 10 + 16, "allowed " + allowed);
        assertTrue(allowed >= 32 * 10, "allowed " + allowed);
    }
}
