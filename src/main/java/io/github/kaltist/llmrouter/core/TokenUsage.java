package io.github.kaltist.llmrouter.core;

/** Token counts reported (or estimated) for one completion. */
public record TokenUsage(int promptTokens, int completionTokens) {

    public TokenUsage {
        if (promptTokens < 0 || completionTokens < 0) {
            throw new IllegalArgumentException("token counts must be non-negative");
        }
    }

    public int total() {
        return promptTokens + completionTokens;
    }

    public static TokenUsage of(int promptTokens, int completionTokens) {
        return new TokenUsage(promptTokens, completionTokens);
    }
}