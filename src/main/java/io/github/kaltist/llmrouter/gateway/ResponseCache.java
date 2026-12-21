package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded, TTL-based, LRU response cache. The key covers tenant, model, messages, temperature and maxTokens,
 * so tenants never see each other's cached answers. Cached hits are returned with cost and latency zero.
 */
public final class ResponseCache {

    private record Key(String model, List<ChatMessage> messages, double temperature, int maxTokens, String tenant) {
    }

    private static final class CacheEntry {
        final ChatResponse response;
        final long expiresAt;

        CacheEntry(ChatResponse response, long expiresAt) {
            this.response = response;
            this.expiresAt = expiresAt;
        }
    }

    private final LinkedHashMap<Key, CacheEntry> entries;
    private final int maxEntries;
    private final long ttlMillis;
    private final RouterClock clock;

    public ResponseCache(int maxEntries, long ttlMillis, RouterClock clock) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be at least 1");
        }
        if (ttlMillis < 0) {
            throw new IllegalArgumentException("ttlMillis must be non-negative");
        }
        this.maxEntries = maxEntries;
        this.ttlMillis = ttlMillis;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, CacheEntry> eldest) {
                return size() > ResponseCache.this.maxEntries;
            }
        };
    }

    public synchronized Optional<ChatResponse> get(ChatRequest request) {
        Key key = keyOf(request);
        CacheEntry entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (clock.nowMillis() >= entry.expiresAt) {
            entries.remove(key);
            return Optional.empty();
        }
        ChatResponse cached = entry.response;
        return Optional.of(new ChatResponse(cached.content(), cached.model(), cached.provider(),
                cached.usage(), 0.0, 0L, true));
    }

    public synchronized void put(ChatRequest request, ChatResponse response) {
        entries.put(keyOf(request), new CacheEntry(response, clock.nowMillis() + ttlMillis));
    }

    public synchronized int size() {
        return entries.size();
    }

    private static Key keyOf(ChatRequest request) {
        return new Key(request.model() == null ? "" : request.model(), request.messages(),
                request.temperature(), request.maxTokens(), request.tenant());
    }
}