package io.github.kaltist.llmrouter.core;

/**
 * A normalised completion returned by the router.
 *
 * @param content   assistant text
 * @param model     model that actually served the request
 * @param provider  gateway-side provider name
 * @param usage     token usage (reported by the upstream or estimated by the adapter)
 * @param costUsd   cost of this call in USD; zero for cache hits
 * @param latencyMs gateway-measured upstream latency; zero for cache hits
 * @param cacheHit  whether the response came from the response cache
 */
public record ChatResponse(String content, String model, String provider, TokenUsage usage,
                           double costUsd, long latencyMs, boolean cacheHit) {
}