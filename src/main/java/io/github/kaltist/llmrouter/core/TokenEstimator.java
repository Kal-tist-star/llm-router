package io.github.kaltist.llmrouter.core;

/**
 * Cheap character-based token estimation used only when an upstream does not report usage
 * and for pre-call cost ranking. Not a real tokenizer.
 */
public final class TokenEstimator {

    private TokenEstimator() {
    }

    /** Roughly four characters per token. Never throws on null. */
    public static int estimateText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return Math.max(1, (text.length() + 3) / 4);
    }

    public static int estimatePrompt(ChatRequest request) {
        int chars = 0;
        for (ChatMessage message : request.messages()) {
            chars += 4; // per-message framing overhead
            chars += message.role().name().length();
            if (message.content() != null) {
                chars += message.content().length();
            }
        }
        return Math.max(1, (chars + 3) / 4);
    }

    /** Conservative upper bound on completion tokens, used for cost-based routing. */
    public static int estimateCompletion(ChatRequest request) {
        return request.maxTokens();
    }
}