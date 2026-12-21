package io.github.kaltist.llmrouter.provider;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;

import java.util.Objects;

/** One upstream LLM backend. Implementations should throw {@link ProviderException} on failure. */
public interface LlmProvider {

    String name();

    /**
     * Performs one upstream call. The returned response's cost, gateway-measured latency, provider name
     * and cache flag are filled in by the router, so providers only need to supply content, model and usage.
     */
    ChatResponse chat(ChatRequest request);

    /** Cheap local liveness signal. Open circuits are tracked separately by the router. */
    default boolean healthy() {
        return true;
    }
}