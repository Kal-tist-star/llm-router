package io.github.kaltist.llmrouter.routing;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.provider.ProviderSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Spreads load evenly across healthy providers by rotating the candidate list. */
public final class RoundRobinRoutingStrategy implements RoutingStrategy {

    private final AtomicInteger next = new AtomicInteger();

    @Override
    public List<ProviderSpec> order(List<ProviderSpec> candidates, ChatRequest request, RoutingContext context) {
        int size = candidates.size();
        if (size <= 1) {
            return List.copyOf(candidates);
        }
        int start = Math.floorMod(next.getAndIncrement(), size);
        List<ProviderSpec> rotated = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            rotated.add(candidates.get((start + i) % size));
        }
        return rotated;
    }
}