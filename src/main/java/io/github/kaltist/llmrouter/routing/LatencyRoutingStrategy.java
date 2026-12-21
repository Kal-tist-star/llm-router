package io.github.kaltist.llmrouter.routing;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.provider.ProviderSpec;

import java.util.Comparator;
import java.util.List;

/** Prefers the provider with the lowest observed EWMA latency; providers without samples go last. */
public final class LatencyRoutingStrategy implements RoutingStrategy {

    @Override
    public List<ProviderSpec> order(List<ProviderSpec> candidates, ChatRequest request, RoutingContext context) {
        LatencyTracker tracker = context.latencyTracker();
        return candidates.stream()
                .sorted(Comparator.<ProviderSpec>comparingDouble(spec -> tracker.ewma(spec.name()))
                        .thenComparingInt(ProviderSpec::priority)
                        .thenComparing(ProviderSpec::name))
                .toList();
    }
}