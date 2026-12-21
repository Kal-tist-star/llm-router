package io.github.kaltist.llmrouter.gateway;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Lock-free counters for observability and tests. */
public final class RouterMetrics {

    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong successes = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong rateLimited = new AtomicLong();
    private final AtomicLong budgetRejected = new AtomicLong();
    private final AtomicLong retries = new AtomicLong();
    private final ConcurrentHashMap<String, AtomicLong> providerAttempts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> providerFailures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> providerSuccesses = new ConcurrentHashMap<>();

    void recordRequest() { requests.incrementAndGet(); }
    void recordSuccess() { successes.incrementAndGet(); }
    void recordFailure() { failures.incrementAndGet(); }
    void recordCacheHit() { cacheHits.incrementAndGet(); }
    void recordRateLimited() { rateLimited.incrementAndGet(); }
    void recordBudgetRejected() { budgetRejected.incrementAndGet(); }
    void recordRetry() { retries.incrementAndGet(); }
    void recordProviderAttempt(String provider) { providerAttempts.computeIfAbsent(provider, k -> new AtomicLong()).incrementAndGet(); }
    void recordProviderFailure(String provider) { providerFailures.computeIfAbsent(provider, k -> new AtomicLong()).incrementAndGet(); }
    void recordProviderSuccess(String provider) { providerSuccesses.computeIfAbsent(provider, k -> new AtomicLong()).incrementAndGet(); }

    public Snapshot snapshot() {
        return new Snapshot(requests.get(), successes.get(), failures.get(), cacheHits.get(),
                rateLimited.get(), budgetRejected.get(), retries.get(),
                copy(providerAttempts), copy(providerFailures), copy(providerSuccesses));
    }

    private static Map<String, Long> copy(Map<String, AtomicLong> source) {
        Map<String, Long> out = new TreeMap<>();
        source.forEach((key, value) -> out.put(key, value.get()));
        return Map.copyOf(out);
    }

    public record Snapshot(long requests, long successes, long failures, long cacheHits, long rateLimited,
                           long budgetRejected, long retries, Map<String, Long> providerAttempts,
                           Map<String, Long> providerFailures, Map<String, Long> providerSuccesses) {
    }
}