package io.github.kaltist.llmrouter.routing;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.provider.LlmProvider;
import io.github.kaltist.llmrouter.provider.ProviderSpec;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RoutingStrategiesTest {

    private record StubProvider(String name) implements LlmProvider {
        @Override
        public ChatResponse chat(ChatRequest request) {
            throw new UnsupportedOperationException("not used by routing tests");
        }
    }

    private static ProviderSpec spec(String name, double promptCost, double completionCost, int priority) {
        return ProviderSpec.of(new StubProvider(name), promptCost, completionCost, priority);
    }

    private static List<String> names(List<ProviderSpec> specs) {
        return specs.stream().map(ProviderSpec::name).toList();
    }

    private final ChatRequest request = ChatRequest.simple("hello");
    private final RoutingContext context = RoutingContext.forTenant("t");

    @Test
    void priorityOrdersLowestNumberFirstAndBreaksTiesByName() {
        List<ProviderSpec> ordered = new PriorityRoutingStrategy().order(
                List.of(spec("a", 1, 1, 2), spec("b", 1, 1, 1), spec("c", 1, 1, 3), spec("d", 1, 1, 1)),
                request, context);
        assertEquals(List.of("b", "d", "a", "c"), names(ordered));
    }

    @Test
    void costOrdersCheapestEstimatedCallFirst() {
        List<ProviderSpec> ordered = new CostRoutingStrategy().order(
                List.of(spec("expensive", 2.0, 4.0, 1), spec("cheap", 0.1, 0.2, 5), spec("free", 0.0, 0.0, 9)),
                request, context);
        assertEquals(List.of("free", "cheap", "expensive"), names(ordered));
    }

    @Test
    void costTiesFallBackToPriority() {
        List<ProviderSpec> ordered = new CostRoutingStrategy().order(
                List.of(spec("z", 1.0, 1.0, 1), spec("a", 1.0, 1.0, 2)),
                request, context);
        assertEquals(List.of("z", "a"), names(ordered));
    }

    @Test
    void costRankingMovesWithRequestedMaxTokens() {
        ProviderSpec completionHeavy = spec("completion-heavy", 0.0, 10.0, 1);
        ProviderSpec promptHeavy = spec("prompt-heavy", 100.0, 0.1, 2);
        ChatRequest shortOutput = new ChatRequest(null, List.of(io.github.kaltist.llmrouter.core.ChatMessage.user("hi")), 0.5, 10, "t");
        ChatRequest longOutput = new ChatRequest(null, List.of(io.github.kaltist.llmrouter.core.ChatMessage.user("hi")), 0.5, 1000, "t");
        CostRoutingStrategy strategy = new CostRoutingStrategy();
        assertEquals(List.of("completion-heavy", "prompt-heavy"), names(strategy.order(List.of(promptHeavy, completionHeavy), shortOutput, context)));
        assertEquals(List.of("prompt-heavy", "completion-heavy"), names(strategy.order(List.of(promptHeavy, completionHeavy), longOutput, context)));
    }

    @Test
    void latencyPrefersProviderWithLowestEwma() {
        LatencyTracker tracker = new LatencyTracker();
        tracker.record("slow", 500);
        tracker.record("fast", 20);
        RoutingContext ctx = new RoutingContext(tracker, "t");
        List<ProviderSpec> ordered = new LatencyRoutingStrategy().order(
                List.of(spec("slow", 1, 1, 1), spec("fast", 1, 1, 2)), request, ctx);
        assertEquals(List.of("fast", "slow"), names(ordered));
    }

    @Test
    void latencyPlacesProvidersWithoutSamplesLastOrderedByPriority() {
        LatencyTracker tracker = new LatencyTracker();
        tracker.record("known", 100);
        RoutingContext ctx = new RoutingContext(tracker, "t");
        List<ProviderSpec> ordered = new LatencyRoutingStrategy().order(
                List.of(spec("unknown-b", 1, 1, 2), spec("unknown-a", 1, 1, 1), spec("known", 1, 1, 5)),
                request, ctx);
        assertEquals(List.of("known", "unknown-a", "unknown-b"), names(ordered));
    }

    @Test
    void roundRobinRotatesAcrossCalls() {
        RoundRobinRoutingStrategy strategy = new RoundRobinRoutingStrategy();
        List<ProviderSpec> candidates = List.of(spec("a", 1, 1, 1), spec("b", 1, 1, 1), spec("c", 1, 1, 1));
        assertEquals(List.of("a", "b", "c"), names(strategy.order(candidates, request, context)));
        assertEquals(List.of("b", "c", "a"), names(strategy.order(candidates, request, context)));
        assertEquals(List.of("c", "a", "b"), names(strategy.order(candidates, request, context)));
        assertEquals(List.of("a", "b", "c"), names(strategy.order(candidates, request, context)));
    }

    @Test
    void roundRobinHandlesSingleCandidate() {
        RoundRobinRoutingStrategy strategy = new RoundRobinRoutingStrategy();
        List<ProviderSpec> candidates = List.of(spec("only", 1, 1, 1));
        assertEquals(List.of("only"), names(strategy.order(candidates, request, context)));
        assertEquals(List.of("only"), names(strategy.order(candidates, request, context)));
    }

    @Test
    void strategiesDoNotMutateTheInputList() {
        List<ProviderSpec> candidates = new ArrayList<>(List.of(spec("z", 1, 1, 9), spec("a", 0.1, 0.1, 1)));
        new PriorityRoutingStrategy().order(candidates, request, context);
        new CostRoutingStrategy().order(candidates, request, context);
        assertEquals(List.of("z", "a"), names(candidates));
    }
}