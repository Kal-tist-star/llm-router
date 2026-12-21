package io.github.kaltist.llmrouter.gateway;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-provider circuit breaker. Opens after a threshold of consecutive failures, rejects calls while open,
 * then allows one half-open probe after the open duration.
 */
public final class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private static final class Entry {
        State state = State.CLOSED;
        int consecutiveFailures;
        long openedAt;
        boolean probeInFlight;
    }

    private final int failureThreshold;
    private final long openDurationMs;
    private final RouterClock clock;
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

    public CircuitBreaker(int failureThreshold, long openDurationMs, RouterClock clock) {
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("failureThreshold must be at least 1");
        }
        if (openDurationMs < 0) {
            throw new IllegalArgumentException("openDurationMs must be non-negative");
        }
        this.failureThreshold = failureThreshold;
        this.openDurationMs = openDurationMs;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** @return true when a call may be attempted right now (acquires the half-open probe token if applicable) */
    public synchronized boolean allow(String name) {
        Entry entry = entries.computeIfAbsent(name, k -> new Entry());
        switch (entry.state) {
            case CLOSED:
                return true;
            case OPEN:
                if (clock.nowMillis() - entry.openedAt >= openDurationMs) {
                    entry.state = State.HALF_OPEN;
                    entry.probeInFlight = true;
                    return true;
                }
                return false;
            case HALF_OPEN:
                if (!entry.probeInFlight) {
                    entry.probeInFlight = true;
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    public synchronized void onSuccess(String name) {
        Entry entry = entries.computeIfAbsent(name, k -> new Entry());
        entry.state = State.CLOSED;
        entry.consecutiveFailures = 0;
        entry.probeInFlight = false;
    }

    public synchronized void onFailure(String name) {
        Entry entry = entries.computeIfAbsent(name, k -> new Entry());
        entry.probeInFlight = false;
        if (entry.state == State.HALF_OPEN) {
            entry.state = State.OPEN;
            entry.openedAt = clock.nowMillis();
            return;
        }
        entry.consecutiveFailures++;
        if (entry.consecutiveFailures >= failureThreshold) {
            entry.state = State.OPEN;
            entry.openedAt = clock.nowMillis();
        }
    }

    public synchronized State state(String name) {
        Entry entry = entries.get(name);
        return entry == null ? State.CLOSED : entry.state;
    }
}