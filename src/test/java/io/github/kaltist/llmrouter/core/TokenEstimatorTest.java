package io.github.kaltist.llmrouter.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenEstimatorTest {

    @Test
    void nullAndEmptyEstimateToZero() {
        assertEquals(0, TokenEstimator.estimateText(null));
        assertEquals(0, TokenEstimator.estimateText(""));
    }

    @Test
    void fourCharactersMakeAboutOneToken() {
        assertEquals(1, TokenEstimator.estimateText("abcd"));
        assertEquals(2, TokenEstimator.estimateText("abcdefgh"));
        assertEquals(1, TokenEstimator.estimateText("a"));
    }

    @Test
    void promptEstimateGrowsWithContentAndCompletionUsesMaxTokens() {
        ChatRequest shortRequest = new ChatRequest(null, List.of(ChatMessage.user("hi")), 0.5, 32, "t");
        ChatRequest longRequest = new ChatRequest(null, List.of(ChatMessage.user("hi".repeat(100))), 0.5, 64, "t");
        assertTrue(TokenEstimator.estimatePrompt(longRequest) > TokenEstimator.estimatePrompt(shortRequest));
        assertTrue(TokenEstimator.estimatePrompt(shortRequest) >= 1);
        assertEquals(64, TokenEstimator.estimateCompletion(longRequest));
    }
}