package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.core.TokenUsage;
import io.github.kaltist.llmrouter.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResponseCacheTest {

    private final MutableClock clock = new MutableClock(1_000);
    private final ChatRequest alpha = ChatRequest.simple("alpha");
    private final ChatRequest beta = ChatRequest.simple("beta");
    private final ChatRequest gamma = ChatRequest.simple("gamma");

    private static ChatResponse response(String content) {
        return new ChatResponse(content, "model-x", "provider-x", new TokenUsage(10, 5), 0.5, 120, false);
    }

    @Test
    void hitReturnsFlaggedCopyWithZeroCostAndLatency() {
        ResponseCache cache = new ResponseCache(8, 1_000, clock);
        cache.put(alpha, response("hi"));
        ChatResponse hit = cache.get(alpha).orElseThrow();
        assertEquals("hi", hit.content());
        assertTrue(hit.cacheHit());
        assertEquals(0.0, hit.costUsd());
        assertEquals(0L, hit.latencyMs());
        assertEquals("provider-x", hit.provider());
        assertEquals(10, hit.usage().promptTokens());
    }

    @Test
    void entriesExpireAfterTtl() {
        ResponseCache cache = new ResponseCache(8, 1_000, clock);
        cache.put(alpha, response("hi"));
        clock.advance(999);
        assertTrue(cache.get(alpha).isPresent());
        clock.advance(1);
        Optional<ChatResponse> expired = cache.get(alpha);
        assertTrue(expired.isEmpty());
        assertEquals(0, cache.size());
    }

    @Test
    void evictsLeastRecentlyUsedEntryBeyondCapacity() {
        ResponseCache cache = new ResponseCache(2, 10_000, clock);
        cache.put(alpha, response("a"));
        cache.put(beta, response("b"));
        assertTrue(cache.get(alpha).isPresent());
        cache.put(gamma, response("c"));
        assertEquals(2, cache.size());
        assertTrue(cache.get(beta).isEmpty());
        assertTrue(cache.get(alpha).isPresent());
        assertTrue(cache.get(gamma).isPresent());
    }

    @Test
    void cacheKeysIncludeTenant() {
        ResponseCache cache = new ResponseCache(8, 10_000, clock);
        cache.put(alpha, response("shared"));
        ChatRequest otherTenant = new ChatRequest(null, List.of(ChatMessage.user("alpha")), 0.7, 256, "other");
        assertFalse(cache.get(otherTenant).isPresent());
        assertTrue(cache.get(alpha).isPresent());
    }

    @Test
    void differentTemperatureMisses() {
        ResponseCache cache = new ResponseCache(8, 10_000, clock);
        cache.put(alpha, response("shared"));
        ChatRequest hotter = new ChatRequest(null, List.of(ChatMessage.user("alpha")), 1.1, 256, "default");
        assertTrue(cache.get(hotter).isEmpty());
    }
}