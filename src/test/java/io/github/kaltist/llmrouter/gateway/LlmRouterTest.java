package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.core.TokenEstimator;
import io.github.kaltist.llmrouter.core.TokenUsage;
import io.github.kaltist.llmrouter.provider.LlmProvider;
import io.github.kaltist.llmrouter.provider.ProviderException;
import io.github.kaltist.llmrouter.provider.ProviderSpec;
import io.github.kaltist.llmrouter.routing.CostRoutingStrategy;
import io.github.kaltist.llmrouter.routing.LatencyRoutingStrategy;
import io.github.kaltist.llmrouter.routing.LatencyTracker;
import io.github.kaltist.llmrouter.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.kaltist.llmrouter.gateway.CircuitBreaker.State.CLOSED;
import static io.github.kaltist.llmrouter.gateway.CircuitBreaker.State.OPEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmRouterTest {

    private static final class ScriptedProvider implements LlmProvider {
        private final String name;
        private final Deque<Object> outcomes = new ArrayDeque<>();
        private final AtomicInteger calls = new AtomicInteger();
        private boolean healthy = true;

        ScriptedProvider(String name, Object... script) {
            this.name = name;
            outcomes.addAll(Arrays.asList(script));
        }

        ScriptedProvider unhealthy() {
            this.healthy = false;
            return this;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean healthy() {
            return healthy;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            calls.incrementAndGet();
            Object next = outcomes.pollFirst();
            if (next == null) {
                throw new ProviderException(name + ": script exhausted", false);
            }
            if (next instanceof ProviderException error) {
                throw error;
            }
            if (next instanceof ChatResponse response) {
                return response;
            }
            return new ChatResponse((String) next, "model-x", name, new TokenUsage(100, 50), 0.0, 0L, false);
        }

        int calls() {
            return calls.get();
        }
    }

    private static ProviderException retryable(String message) {
        return new ProviderException(message, true);
    }

    private static ProviderException fatal(String message) {
        return new ProviderException(message, false);
    }

    private static ProviderSpec spec(LlmProvider provider, double promptCost, double completionCost, int priority) {
        return ProviderSpec.of(provider, promptCost, completionCost, priority);
    }

    private static LlmRouter.Builder base(MutableClock clock, ProviderSpec... specs) {
        return LlmRouter.builder()
                .providers(specs)
                .clock(clock)
                .rateLimiter(new TokenBucketRateLimiter(1000, 1000.0, clock))
                .cache(new ResponseCache(64, 60_000L, clock))
                .circuitBreaker(new CircuitBreaker(5, 30_000L, clock))
                .retryPolicy(new RetryPolicy(2, 0));
    }

    @Test
    void costRoutingChoosesTheCheapestProvider() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider cheap = new ScriptedProvider("cheap", "cheap reply");
        ScriptedProvider pricey = new ScriptedProvider("pricey", "pricey reply");
        LlmRouter router = base(clock, spec(pricey, 2.0, 4.0, 1), spec(cheap, 0.1, 0.2, 2))
                .routingStrategy(new CostRoutingStrategy()).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("cheap", response.provider());
        assertEquals("cheap reply", response.content());
        assertFalse(response.cacheHit());
        assertEquals(0.02, response.costUsd(), 1e-9);
        assertEquals(0, pricey.calls());
        assertEquals(1, cheap.calls());
    }

    @Test
    void priorityRoutingPrefersLowerNumber() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider secondary = new ScriptedProvider("secondary", "second");
        ScriptedProvider primary = new ScriptedProvider("primary", "first");
        LlmRouter router = base(clock, spec(secondary, 1, 1, 2), spec(primary, 1, 1, 1)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("primary", response.provider());
        assertEquals("first", response.content());
        assertEquals(0, secondary.calls());
    }

    @Test
    void retryableFailuresAreRetriedThenFailedOver() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider primary = new ScriptedProvider("primary", retryable("down"), retryable("down"));
        ScriptedProvider backup = new ScriptedProvider("backup", "backup reply");
        LlmRouter router = base(clock, spec(primary, 1, 1, 1), spec(backup, 1, 1, 2)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("backup", response.provider());
        assertEquals(2, primary.calls());
        assertEquals(1, backup.calls());
        RouterMetrics.Snapshot snapshot = router.metrics().snapshot();
        assertEquals(1L, snapshot.requests());
        assertEquals(1L, snapshot.successes());
        assertEquals(0L, snapshot.failures());
        assertEquals(1L, snapshot.retries());
        assertEquals(2L, snapshot.providerAttempts().get("primary").longValue());
        assertEquals(1L, snapshot.providerAttempts().get("backup").longValue());
        assertEquals(2L, snapshot.providerFailures().get("primary").longValue());
        assertEquals(1L, snapshot.providerSuccesses().get("backup").longValue());
    }

    @Test
    void nonRetryableFailureSkipsRetriesAndFailsOver() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider primary = new ScriptedProvider("primary", fatal("bad request"));
        ScriptedProvider backup = new ScriptedProvider("backup", "ok");
        LlmRouter router = base(clock, spec(primary, 1, 1, 1), spec(backup, 1, 1, 2))
                .retryPolicy(new RetryPolicy(4, 0)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("backup", response.provider());
        assertEquals(1, primary.calls());
        assertEquals(0L, router.metrics().snapshot().retries());
    }

    @Test
    void transientFailureRecoversOnSameProviderAfterRetry() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider provider = new ScriptedProvider("p", retryable("flaky"), "recovered");
        LlmRouter router = base(clock, spec(provider, 1, 1, 1)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("p", response.provider());
        assertEquals("recovered", response.content());
        assertEquals(2, provider.calls());
        assertEquals(1L, router.metrics().snapshot().retries());
        assertEquals(1, router.ledger().usage("default").requests());
    }

    @Test
    void retriesUseLinearBackoff() {
        MutableClock clock = new MutableClock(1_000);
        List<Long> slept = new ArrayList<>();
        ScriptedProvider provider = new ScriptedProvider("p", retryable("1"), retryable("2"), "third time");
        LlmRouter router = base(clock, spec(provider, 1, 1, 1))
                .retryPolicy(new RetryPolicy(3, 100))
                .sleeper(slept::add)
                .build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("third time", response.content());
        assertEquals(List.of(100L, 200L), slept);
    }

    @Test
    void allProvidersFailingRaisesRouterException() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider primary = new ScriptedProvider("primary", retryable("down"), retryable("still down"));
        LlmRouter router = base(clock, spec(primary, 1, 1, 1)).build();

        RouterException error = assertThrows(RouterException.class, () -> router.chat(ChatRequest.simple("hello")));

        assertTrue(error.getMessage().contains("2 attempt(s)"));
        assertTrue(error.getCause() instanceof ProviderException);
        assertEquals(1L, router.metrics().snapshot().failures());
        assertEquals(0L, router.metrics().snapshot().successes());
        assertEquals(0, router.ledger().usage("default").requests());
        assertEquals(0, router.cache().size());
    }

    @Test
    void openCircuitSkipsProviderUntilTimeoutThenProbes() {
        MutableClock clock = new MutableClock(1_000_000);
        ScriptedProvider primary = new ScriptedProvider("primary",
                retryable("down"), retryable("down"), "recovered");
        ScriptedProvider backup = new ScriptedProvider("backup", "b1", "b2", "b3");
        LlmRouter router = base(clock, spec(primary, 1, 1, 1), spec(backup, 1, 1, 2))
                .retryPolicy(new RetryPolicy(1, 0))
                .circuitBreaker(new CircuitBreaker(2, 30_000L, clock))
                .build();

        assertEquals("backup", router.chat(ChatRequest.simple("q1")).provider());
        assertEquals("backup", router.chat(ChatRequest.simple("q2")).provider());
        assertEquals(OPEN, router.circuitState("primary"));

        assertEquals("backup", router.chat(ChatRequest.simple("q3")).provider());
        assertEquals(2, primary.calls());
        assertEquals(3, backup.calls());

        clock.advance(30_000);
        ChatResponse recovered = router.chat(ChatRequest.simple("q4"));
        assertEquals("primary", recovered.provider());
        assertEquals("recovered", recovered.content());
        assertEquals(CLOSED, router.circuitState("primary"));
        assertEquals(3, backup.calls());
    }

    @Test
    void cacheHitSkipsProviderAndIsFree() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider provider = new ScriptedProvider("p", "hello");
        LlmRouter router = base(clock, spec(provider, 1.0, 2.0, 1)).build();
        ChatRequest request = ChatRequest.simple("same question");

        ChatResponse first = router.chat(request);
        ChatResponse second = router.chat(request);

        assertEquals(0.2, first.costUsd(), 1e-9);
        assertFalse(first.cacheHit());
        assertTrue(second.cacheHit());
        assertEquals("hello", second.content());
        assertEquals("p", second.provider());
        assertEquals(0.0, second.costUsd());
        assertEquals(0L, second.latencyMs());
        assertEquals(1, provider.calls());
        assertEquals(1L, router.metrics().snapshot().cacheHits());
        assertEquals(2L, router.metrics().snapshot().successes());
        assertEquals(1, router.ledger().usage("default").requests());
        assertEquals(0.2, router.ledger().spent("default"), 1e-9);
    }

    @Test
    void cacheKeysIncludeTenant() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider provider = new ScriptedProvider("p", "r1", "r2");
        LlmRouter router = base(clock, spec(provider, 0, 0, 1)).build();

        ChatResponse a = router.chat(ChatRequest.of("a", ChatMessage.user("hi")));
        ChatResponse b = router.chat(ChatRequest.of("b", ChatMessage.user("hi")));

        assertFalse(a.cacheHit());
        assertFalse(b.cacheHit());
        assertEquals(2, provider.calls());
    }

    @Test
    void rateLimitRejectsExcessRequestsAndRefillsOverTime() {
        MutableClock clock = new MutableClock(0);
        ScriptedProvider provider = new ScriptedProvider("p", "r1", "r2", "r3");
        LlmRouter router = base(clock, spec(provider, 0, 0, 1))
                .rateLimiter(new TokenBucketRateLimiter(2, 1.0, clock))
                .build();

        router.chat(ChatRequest.simple("q1"));
        router.chat(ChatRequest.simple("q2"));
        assertThrows(RateLimitExceededException.class, () -> router.chat(ChatRequest.simple("q3")));
        assertEquals(1L, router.metrics().snapshot().rateLimited());
        assertEquals(3L, router.metrics().snapshot().requests());
        assertEquals(2L, router.metrics().snapshot().successes());

        clock.advance(1_000);
        assertEquals("r3", router.chat(ChatRequest.simple("q4")).content());
        assertEquals(3, provider.calls());
    }

    @Test
    void budgetBreachRejectsFurtherRequestsAndAlertsOnce() {
        MutableClock clock = new MutableClock(1_000);
        List<String> alerts = new ArrayList<>();
        UsageLedger ledger = new UsageLedger((tenant, spent, budget) -> alerts.add(tenant));
        ledger.setBudget("team", 0.05);
        ScriptedProvider provider = new ScriptedProvider("p", "ok");
        LlmRouter router = base(clock, spec(provider, 1.0, 1.0, 1)).ledger(ledger).build();

        ChatResponse first = router.chat(ChatRequest.of("team", ChatMessage.user("q1")));
        assertEquals(0.15, first.costUsd(), 1e-9);
        assertEquals(List.of("team"), alerts);

        BudgetExceededException error = assertThrows(BudgetExceededException.class,
                () -> router.chat(ChatRequest.of("team", ChatMessage.user("q2"))));
        assertEquals("team", error.tenant());
        assertEquals(1, provider.calls());
        assertEquals(1L, router.metrics().snapshot().budgetRejected());
        assertEquals(1, alerts.size());
    }

    @Test
    void latencyRoutingPrefersFasterProvider() {
        MutableClock clock = new MutableClock(1_000);
        LatencyTracker tracker = new LatencyTracker();
        tracker.record("slow", 500);
        tracker.record("fast", 20);
        ScriptedProvider slow = new ScriptedProvider("slow", "slow reply");
        ScriptedProvider fast = new ScriptedProvider("fast", "fast reply");
        LlmRouter router = base(clock, spec(slow, 1, 1, 1), spec(fast, 1, 1, 2))
                .routingStrategy(new LatencyRoutingStrategy())
                .latencyTracker(tracker)
                .build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("fast", response.provider());
        assertEquals(0, slow.calls());
    }

    @Test
    void costUsesUsageReportedByProvider() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider provider = new ScriptedProvider("p",
                new ChatResponse("x", "model-x", "p", new TokenUsage(1000, 500), 0.0, 0L, false));
        LlmRouter router = base(clock, spec(provider, 2.0, 4.0, 1)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals(4.0, response.costUsd(), 1e-9);
        assertEquals(4.0, router.ledger().spent("default"), 1e-9);
    }

    @Test
    void providerWithoutUsageFallsBackToEstimator() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider provider = new ScriptedProvider("p",
                new ChatResponse("abcd", "model-x", "p", null, 0.0, 0L, false));
        LlmRouter router = base(clock, spec(provider, 1.0, 1.0, 1)).build();
        ChatRequest request = ChatRequest.simple("hello world");

        ChatResponse response = router.chat(request);

        assertNotNull(response.usage());
        assertEquals(TokenEstimator.estimatePrompt(request), response.usage().promptTokens());
        assertEquals(1, response.usage().completionTokens());
        double expectedCost = (TokenEstimator.estimatePrompt(request) + 1) / 1000.0;
        assertEquals(expectedCost, response.costUsd(), 1e-9);
    }

    @Test
    void unhealthyProvidersAreSkipped() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider bad = new ScriptedProvider("bad", "never").unhealthy();
        ScriptedProvider good = new ScriptedProvider("good", "ok");
        LlmRouter router = base(clock, spec(bad, 0, 0, 1), spec(good, 1, 1, 2)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals("good", response.provider());
        assertEquals(0, bad.calls());
    }

    @Test
    void noHealthyProvidersRaisesRouterException() {
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider bad = new ScriptedProvider("bad", "never").unhealthy();
        LlmRouter router = base(clock, spec(bad, 0, 0, 1)).build();

        RouterException error = assertThrows(RouterException.class, () -> router.chat(ChatRequest.simple("hello")));

        assertTrue(error.getMessage().contains("no healthy providers"));
        assertEquals(1L, router.metrics().snapshot().failures());
    }

    @Test
    void builderRejectsEmptyAndDuplicateProviders() {
        assertThrows(IllegalStateException.class, () -> LlmRouter.builder().build());
        MutableClock clock = new MutableClock(1_000);
        ScriptedProvider one = new ScriptedProvider("dup", "a");
        ScriptedProvider two = new ScriptedProvider("dup", "b");
        assertThrows(IllegalArgumentException.class,
                () -> base(clock, spec(one, 1, 1, 1), spec(two, 1, 1, 2)).build());
    }

    @Test
    void gatewayMeasuresLatencyUsingInjectedClock() {
        MutableClock clock = new MutableClock(1_000);
        LlmProvider provider = new LlmProvider() {
            @Override
            public String name() {
                return "p";
            }

            @Override
            public ChatResponse chat(ChatRequest request) {
                clock.advance(50);
                return new ChatResponse("ok", "m", "p", new TokenUsage(1, 1), 0.0, 0L, false);
            }
        };
        LlmRouter router = base(clock, spec(provider, 0, 0, 1)).build();

        ChatResponse response = router.chat(ChatRequest.simple("hello"));

        assertEquals(50L, response.latencyMs());
        assertEquals(50.0, router.latencyTracker().ewma("p"), 1e-9);
    }
}