package io.github.kaltist.llmrouter.routing;

import java.util.Objects;

/** Per-router state available to routing strategies. */
public record RoutingContext(LatencyTracker latencyTracker, String tenant) {

    public RoutingContext {
        Objects.requireNonNull(latencyTracker, "latencyTracker");
    }

    public static RoutingContext forTenant(String tenant) {
        return new RoutingContext(new LatencyTracker(), tenant);
    }
}