package io.github.kaltist.llmrouter.core;

import java.util.List;

/**
 * A provider-agnostic completion request.
 *
 * @param model       optional model override; providers fall back to their configured default when null/blank
 * @param messages    non-empty conversation, system first
 * @param temperature sampling temperature in [0, 2]
 * @param maxTokens   upper bound on completion tokens, used for cost-based routing estimates
 * @param tenant      caller identity used for rate limiting, caching and budgets (defaults to "default")
 */
public record ChatRequest(String model, List<ChatMessage> messages, double temperature, int maxTokens, String tenant) {

    public static final String DEFAULT_TENANT = "default";

    public ChatRequest {
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        messages = List.copyOf(messages);
        if (Double.isNaN(temperature) || temperature < 0.0 || temperature > 2.0) {
            throw new IllegalArgumentException("temperature must be within [0, 2]");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
        if (tenant == null || tenant.isBlank()) {
            tenant = DEFAULT_TENANT;
        }
    }

    public static ChatRequest of(String tenant, ChatMessage... messages) {
        return new ChatRequest(null, List.of(messages), 0.7, 256, tenant);
    }

    public static ChatRequest simple(String userPrompt) {
        return new ChatRequest(null, List.of(ChatMessage.user(userPrompt)), 0.7, 256, DEFAULT_TENANT);
    }
}