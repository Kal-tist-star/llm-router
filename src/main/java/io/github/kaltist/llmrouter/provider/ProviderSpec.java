package io.github.kaltist.llmrouter.provider;

import java.util.Objects;

/**
 * A provider plus the commercial/routing metadata the gateway needs.
 *
 * @param provider           the upstream adapter
 * @param promptCostPer1K    USD per 1,000 prompt tokens
 * @param completionCostPer1K USD per 1,000 completion tokens
 * @param priority           lower number = preferred
 */
public record ProviderSpec(LlmProvider provider, double promptCostPer1K, double completionCostPer1K, int priority) {

    public ProviderSpec {
        Objects.requireNonNull(provider, "provider");
        if (provider.name() == null || provider.name().isBlank()) {
            throw new IllegalArgumentException("provider name must not be blank");
        }
        if (Double.isNaN(promptCostPer1K) || Double.isNaN(completionCostPer1K)
                || promptCostPer1K < 0 || completionCostPer1K < 0) {
            throw new IllegalArgumentException("costs must be non-negative");
        }
    }

    public String name() {
        return provider.name();
    }

    public double estimateCost(int promptTokens, int completionTokens) {
        return promptTokens / 1000.0 * promptCostPer1K + completionTokens / 1000.0 * completionCostPer1K;
    }

    public static ProviderSpec of(LlmProvider provider, double promptCostPer1K, double completionCostPer1K, int priority) {
        return new ProviderSpec(provider, promptCostPer1K, completionCostPer1K, priority);
    }

    public static ProviderSpec free(LlmProvider provider, int priority) {
        return new ProviderSpec(provider, 0.0, 0.0, priority);
    }
}