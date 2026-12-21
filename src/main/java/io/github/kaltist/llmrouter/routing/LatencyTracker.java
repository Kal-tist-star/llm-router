package io.github.kaltist.llmrouter.routing;

import java.util.concurrent.ConcurrentHashMap;

/** Exponentially weighted moving average of provider latency, kept per provider name. */
public final class LatencyTracker {

    private static final double ALPHA = 0.3;
    private final ConcurrentHashMap<String, Double> averages = new ConcurrentHashMap<>();

    public void record(String provider, long latencyMs) {
        double sample = Math.max(0L, latencyMs);
        averages.compute(provider, (k, previous) ->
                previous == null ? sample : (1 - ALPHA) * previous + ALPHA * sample);
    }

    /** Current EWMA, or {@link Double#POSITIVE_INFINITY} when nothing has been recorded yet. */
    public double ewma(String provider) {
        Double value = averages.get(provider);
        return value == null ? Double.POSITIVE_INFINITY : value;
    }

    public boolean knows(String provider) {
        return averages.containsKey(provider);
    }
}