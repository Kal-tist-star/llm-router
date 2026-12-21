package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenBucketRateLimiterTest {

    private final MutableClock clock = new MutableClock(0);

    @Test
    void allowsUpToBurstCapacityThenRejects() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(2, 1.0, clock);
        assertTrue(limiter.tryAcquire("t"));
        assertTrue(limiter.tryAcquire("t"));
        assertFalse(limiter.tryAcquire("t"));
    }

    @Test
    void refillsProportionallyToElapsedTime() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(2, 1.0, clock);
        assertTrue(limiter.tryAcquire("t"));
        assertTrue(limiter.tryAcquire("t"));
        assertFalse(limiter.tryAcquire("t"));
        clock.advance(500);
        assertFalse(limiter.tryAcquire("t"));
        clock.advance(500);
        assertTrue(limiter.tryAcquire("t"));
        assertFalse(limiter.tryAcquire("t"));
    }

    @Test
    void refillIsCappedAtCapacity() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(2, 1.0, clock);
        assertTrue(limiter.tryAcquire("t"));
        assertTrue(limiter.tryAcquire("t"));
        clock.advance(100_000);
        assertTrue(limiter.tryAcquire("t"));
        assertTrue(limiter.tryAcquire("t"));
        assertFalse(limiter.tryAcquire("t"));
    }

    @Test
    void tenantsHaveIndependentBuckets() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1, 1.0, clock);
        assertTrue(limiter.tryAcquire("a"));
        assertFalse(limiter.tryAcquire("a"));
        assertTrue(limiter.tryAcquire("b"));
    }
}