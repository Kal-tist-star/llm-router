package io.github.kaltist.llmrouter.demo;

import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.core.TokenEstimator;
import io.github.kaltist.llmrouter.core.TokenUsage;
import io.github.kaltist.llmrouter.provider.LlmProvider;
import io.github.kaltist.llmrouter.provider.ProviderException;

import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic in-process provider used by DemoMain: no network, no API key. */
public final class FakeProvider implements LlmProvider {

    private final String name;
    private final long latencyMs;
    private final AtomicInteger remainingFailures;
    private final AtomicInteger calls = new AtomicInteger();

    public FakeProvider(String name, long latencyMs, int failures) {
        this.name = name;
        this.latencyMs = latencyMs;
        this.remainingFailures = new AtomicInteger(failures);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        calls.incrementAndGet();
        if (latencyMs > 0) {
            try {
                Thread.sleep(latencyMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ProviderException(name + ": interrupted", false, e);
            }
        }
        if (remainingFailures.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
            throw new ProviderException(name + ": simulated upstream failure", true);
        }
        String lastUser = "";
        for (int i = request.messages().size() - 1; i >= 0; i--) {
            if (request.messages().get(i).role() == ChatMessage.Role.USER) {
                lastUser = request.messages().get(i).content();
                break;
            }
        }
        String content = "[" + name + "] " + lastUser;
        TokenUsage usage = new TokenUsage(TokenEstimator.estimatePrompt(request),
                TokenEstimator.estimateText(content));
        String model = request.model() != null ? request.model() : name + "-default";
        return new ChatResponse(content, model, name, usage, 0.0, latencyMs, false);
    }

    public int calls() {
        return calls.get();
    }
}