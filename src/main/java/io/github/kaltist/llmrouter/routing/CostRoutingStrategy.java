package io.github.kaltist.llmrouter.routing;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.TokenEstimator;
import io.github.kaltist.llmrouter.provider.ProviderSpec;

import java.util.Comparator;
import java.util.List;

/**
 * Ranks providers by estimated cost for this request: estimated prompt tokens plus maxTokens as the
 * completion upper bound, multiplied by each provider's per-1K prices. Ties fall back to priority.
 */
public final class CostRoutingStrategy implements RoutingStrategy {

    @Override
    public List<ProviderSpec> order(List<ProviderSpec> candidates, ChatRequest request, RoutingContext context) {
        int promptTokens = TokenEstimator.estimatePrompt(request);
        int completionTokens = TokenEstimator.estimateCompletion(request);
        return candidates.stream()
                .sorted(Comparator.<ProviderSpec>comparingDouble(
                                spec -> spec.estimateCost(promptTokens, completionTokens))
                        .thenComparingInt(ProviderSpec::priority)
                        .thenComparing(ProviderSpec::name))
                .toList();
    }
}