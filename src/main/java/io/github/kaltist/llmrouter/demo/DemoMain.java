package io.github.kaltist.llmrouter.demo;

import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.gateway.BudgetExceededException;
import io.github.kaltist.llmrouter.gateway.CircuitBreaker;
import io.github.kaltist.llmrouter.gateway.LlmRouter;
import io.github.kaltist.llmrouter.gateway.RateLimitExceededException;
import io.github.kaltist.llmrouter.gateway.RetryPolicy;
import io.github.kaltist.llmrouter.gateway.RouterClock;
import io.github.kaltist.llmrouter.gateway.TokenBucketRateLimiter;
import io.github.kaltist.llmrouter.gateway.UsageLedger;
import io.github.kaltist.llmrouter.provider.ProviderSpec;
import io.github.kaltist.llmrouter.routing.CostRoutingStrategy;

import java.util.List;
import java.util.Locale;

/**
 * Runs a handful of deterministic scenarios against in-memory fake providers so the routing,
 * failover, caching, rate limiting and budget behaviour can be seen without any network access.
 */
public final class DemoMain {

    private DemoMain() {
    }

    public static void main(String[] args) {
        System.out.println("llm-router demo: routing, failover, caching, rate limiting and budgets (no network needed)");
        costRouting();
        failoverAndCircuitBreaker();
        cacheAndRetry();
        rateLimitAndBudget();
    }

    private static void header(String title) {
        System.out.println();
        System.out.println("=== " + title + " ===");
    }

    private static String money(double usd) {
        return String.format(Locale.ROOT, "%.6f USD", usd);
    }

    private static void printResponse(String label, ChatResponse response) {
        System.out.printf(Locale.ROOT, "%s -> provider=%s model=%s latency=%dms cost=%s cacheHit=%s tokens=%d+%d%n",
                label, response.provider(), response.model(), response.latencyMs(), money(response.costUsd()),
                response.cacheHit(), response.usage().promptTokens(), response.usage().completionTokens());
    }

    private static void costRouting() {
        header("1. Cost-based routing");
        FakeProvider openai = new FakeProvider("openai", 15, 0);
        FakeProvider deepseek = new FakeProvider("deepseek", 25, 0);
        FakeProvider ollama = new FakeProvider("ollama", 40, 0);
        LlmRouter router = LlmRouter.builder()
                .providers(ProviderSpec.of(openai, 2.50, 10.00, 1),
                        ProviderSpec.of(deepseek, 0.27, 1.10, 2),
                        ProviderSpec.free(ollama, 3))
                .routingStrategy(new CostRoutingStrategy())
                .build();
        ChatRequest request = new ChatRequest(null,
                List.of(ChatMessage.system("You are a concise assistant."),
                        ChatMessage.user("Summarise the CAP theorem in one sentence.")),
                0.3, 128, "team-a");
        printResponse("cost strategy picks", router.chat(request));
        System.out.println("prices per 1K tokens (prompt/completion): openai 2.50/10.00, deepseek 0.27/1.10, ollama free");
        System.out.printf(Locale.ROOT, "calls: openai=%d deepseek=%d ollama=%d%n",
                openai.calls(), deepseek.calls(), ollama.calls());
    }

    private static void failoverAndCircuitBreaker() {
        header("2. Retry and failover");
        FakeProvider primary = new FakeProvider("primary", 5, 2);
        FakeProvider backup = new FakeProvider("backup", 10, 0);
        LlmRouter router = LlmRouter.builder()
                .providers(ProviderSpec.of(primary, 0.5, 1.5, 1), ProviderSpec.of(backup, 0.6, 1.8, 2))
                .retryPolicy(new RetryPolicy(2, 5))
                .circuitBreaker(new CircuitBreaker(3, 30_000, RouterClock.system()))
                .build();
        ChatResponse response = router.chat(ChatRequest.simple("hello from the demo"));
        printResponse("first call", response);
        System.out.printf(Locale.ROOT, "calls: primary=%d (2 failed attempts) backup=%d%n",
                primary.calls(), backup.calls());

        header("3. Circuit breaker opens after repeated failures");
        FakeProvider flaky = new FakeProvider("flaky", 0, 99);
        FakeProvider steady = new FakeProvider("steady", 0, 0);
        LlmRouter guarded = LlmRouter.builder()
                .providers(ProviderSpec.of(flaky, 0, 0, 1), ProviderSpec.of(steady, 0, 0, 2))
                .retryPolicy(new RetryPolicy(1, 0))
                .circuitBreaker(new CircuitBreaker(2, 30_000, RouterClock.system()))
                .build();
        for (int i = 1; i <= 3; i++) {
            ChatResponse served = guarded.chat(ChatRequest.simple("request " + i));
            System.out.printf(Locale.ROOT, "call %d -> provider=%s, flaky circuit=%s, flaky calls=%d%n",
                    i, served.provider(), guarded.circuitState("flaky"), flaky.calls());
        }
    }

    private static void cacheAndRetry() {
        header("4. Transient retry + response cache");
        FakeProvider primary = new FakeProvider("primary", 3, 1);
        LlmRouter router = LlmRouter.builder()
                .providers(ProviderSpec.of(primary, 0.5, 1.5, 1))
                .retryPolicy(new RetryPolicy(2, 5))
                .build();
        ChatRequest request = ChatRequest.simple("What is an LLM gateway?");
        printResponse("first call (retried once)", router.chat(request));
        printResponse("second identical call", router.chat(request));
        System.out.println("calls to provider=" + primary.calls()
                + " (first call retried, second served from cache)");
    }

    private static void rateLimitAndBudget() {
        header("5. Per-tenant rate limit");
        FakeProvider primary = new FakeProvider("primary", 0, 0);
        LlmRouter router = LlmRouter.builder()
                .providers(ProviderSpec.of(primary, 0.5, 1.5, 1))
                .rateLimiter(new TokenBucketRateLimiter(2, 0.5, RouterClock.system()))
                .build();
        for (int i = 1; i <= 3; i++) {
            try {
                ChatResponse response = router.chat(ChatRequest.simple("burst request " + i));
                System.out.println("request " + i + " -> served by " + response.provider());
            } catch (RateLimitExceededException e) {
                System.out.println("request " + i + " -> rejected: " + e.getMessage());
            }
        }

        header("6. Per-tenant budget");
        UsageLedger ledger = new UsageLedger(new UsageLedger.LoggingAlertSink());
        ledger.setBudget("team-a", 0.00001);
        FakeProvider paid = new FakeProvider("paid", 0, 0);
        LlmRouter budgeted = LlmRouter.builder()
                .providers(ProviderSpec.of(paid, 1.0, 2.0, 1))
                .ledger(ledger)
                .build();
        ChatResponse first = budgeted.chat(ChatRequest.of("team-a", ChatMessage.user("first question")));
        printResponse("first call", first);
        System.out.println("budget spent=" + money(ledger.spent("team-a")));
        try {
            budgeted.chat(ChatRequest.of("team-a", ChatMessage.user("second question")));
        } catch (BudgetExceededException e) {
            System.out.println("second call -> rejected: " + e.getMessage());
        }

        header("Metrics snapshot");
        System.out.println(budgeted.metrics().snapshot());
    }
}