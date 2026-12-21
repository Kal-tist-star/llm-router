package io.github.kaltist.llmrouter.gateway;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** In-process token bucket per tenant: up to {@code capacity} burst requests, refilling continuously. */
public final class TokenBucketRateLimiter {

    private static final class Bucket {
        double tokens;
        long lastRefillAt;

        Bucket(double tokens, long lastRefillAt) {
            this.tokens = tokens;
            this.lastRefillAt = lastRefillAt;
        }
    }

    private final int capacity;
    private final double refillPerSecond;
    private final RouterClock clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(int capacity, double refillPerSecond, RouterClock clock) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        if (!(refillPerSecond > 0)) {
            throw new IllegalArgumentException("refillPerSecond must be positive");
        }
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public boolean tryAcquire(String tenant) {
        Bucket bucket = buckets.computeIfAbsent(tenant, k -> new Bucket(capacity, clock.nowMillis()));
        synchronized (bucket) {
            long now = clock.nowMillis();
            long elapsed = now - bucket.lastRefillAt;
            if (elapsed > 0) {
                bucket.tokens = Math.min(capacity, bucket.tokens + elapsed / 1000.0 * refillPerSecond);
                bucket.lastRefillAt = now;
            }
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}