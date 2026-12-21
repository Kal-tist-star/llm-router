package io.github.kaltist.llmrouter.routing;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.provider.ProviderSpec;

import java.util.Comparator;
import java.util.List;

/** Preferred provider first (lowest priority number); ties broken by name for determinism. */
public final class PriorityRoutingStrategy implements RoutingStrategy {

    @Override
    public List<ProviderSpec> order(List<ProviderSpec> candidates, ChatRequest request, RoutingContext context) {
        return candidates.stream()
                .sorted(Comparator.comparingInt(ProviderSpec::priority).thenComparing(ProviderSpec::name))
                .toList();
    }
}