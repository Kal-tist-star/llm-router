package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.core.TokenEstimator;
import io.github.kaltist.llmrouter.core.TokenUsage;
import io.github.kaltist.llmrouter.provider.ProviderException;
import io.github.kaltist.llmrouter.provider.ProviderSpec;
import io.github.kaltist.llmrouter.routing.LatencyTracker;
import io.github.kaltist.llmrouter.routing.PriorityRoutingStrategy;
import io.github.kaltist.llmrouter.routing.RoutingContext;
import io.github.kaltist.llmrouter.routing.RoutingStrategy;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Provider-agnostic gateway around one or more LLM providers.
 *
 * <p>Request lifecycle: budget pre-check -&gt; per-tenant rate limit -&gt; response cache -&gt;
 * routing order -&gt; per-provider circuit breaker, retry and failover -&gt; accounting, caching, metrics.</p>
 */
public final class LlmRouter {

    private final List<ProviderSpec> providers;
    private final RoutingStrategy routingStrategy;
    private final RetryPolicy retryPolicy;
    private final CircuitBreaker circuitBreaker;
    private final TokenBucketRateLimiter rateLimiter;
    private final ResponseCache cache;
    private final UsageLedger ledger;
    private final RouterMetrics metrics;
    private final LatencyTracker latencyTracker;
    private final RouterClock clock;
    private final Sleeper sleeper;
    private final RoutingContext routingContext;

    private LlmRouter(Builder builder, RouterClock clock, RoutingStrategy routingStrategy,
                      RetryPolicy retryPolicy, CircuitBreaker circuitBreaker,
                      TokenBucketRateLimiter rateLimiter, ResponseCache cache, UsageLedger ledger,
                      RouterMetrics metrics, LatencyTracker latencyTracker, Sleeper sleeper) {
        this.providers = List.copyOf(builder.providers);
        this.clock = clock;
        this.routingStrategy = routingStrategy;
        this.retryPolicy = retryPolicy;
        this.circuitBreaker = circuitBreaker;
        this.rateLimiter = rateLimiter;
        this.cache = cache;
        this.ledger = ledger;
        this.metrics = metrics;
        this.latencyTracker = latencyTracker;
        this.sleeper = sleeper;
        this.routingContext = new RoutingContext(latencyTracker, null);
    }

    public static Builder builder() {
        return new Builder();
    }

    public ChatResponse chat(ChatRequest request) {
        Objects.requireNonNull(request, "request");
        metrics.recordRequest();
        String tenant = request.tenant();

        if (ledger.isOverBudget(tenant)) {
            metrics.recordBudgetRejected();
            throw new BudgetExceededException(tenant, ledger.spent(tenant), ledger.budget(tenant));
        }
        if (!rateLimiter.tryAcquire(tenant)) {
            metrics.recordRateLimited();
            throw new RateLimitExceededException(tenant);
        }
        Optional<ChatResponse> cached = cache.get(request);
        if (cached.isPresent()) {
            metrics.recordCacheHit();
            metrics.recordSuccess();
            return cached.get();
        }

        List<ProviderSpec> candidates = providers.stream().filter(spec -> spec.provider().healthy()).toList();
        if (candidates.isEmpty()) {
            metrics.recordFailure();
            throw new RouterException("no healthy providers configured");
        }
        List<ProviderSpec> ordered = routingStrategy.order(candidates, request, routingContext);

        int attempts = 0;
        int skipped = 0;
        RuntimeException lastError = null;

        for (ProviderSpec spec : ordered) {
            String name = spec.name();
            for (int attempt = 1; attempt <= retryPolicy.maxAttempts(); attempt++) {
                if (!circuitBreaker.allow(name)) {
                    skipped++;
                    break;
                }
                attempts++;
                metrics.recordProviderAttempt(name);
                long startedAt = clock.nowMillis();
                try {
                    ChatResponse raw = spec.provider().chat(request);
                    long latencyMs = Math.max(0L, clock.nowMillis() - startedAt);
                    if (raw == null) {
                        throw new ProviderException(name + ": provider returned null", false);
                    }
                    TokenUsage usage = raw.usage() != null ? raw.usage()
                            : new TokenUsage(TokenEstimator.estimatePrompt(request),
                                    TokenEstimator.estimateText(raw.content()));
                    double cost = spec.estimateCost(usage.promptTokens(), usage.completionTokens());
                    ChatResponse response = new ChatResponse(raw.content(), raw.model(), name, usage,
                            cost, latencyMs, false);
                    circuitBreaker.onSuccess(name);
                    latencyTracker.record(name, latencyMs);
                    ledger.record(tenant, usage, cost);
                    cache.put(request, response);
                    metrics.recordProviderSuccess(name);
                    metrics.recordSuccess();
                    return response;
                } catch (RuntimeException e) {
                    lastError = e;
                    circuitBreaker.onFailure(name);
                    metrics.recordProviderFailure(name);
                    boolean retryable = e instanceof ProviderException providerError && providerError.retryable();
                    if (!retryable || attempt >= retryPolicy.maxAttempts()) {
                        break;
                    }
                    metrics.recordRetry();
                    backoff(retryPolicy.backoffMs(attempt));
                }
            }
        }

        metrics.recordFailure();
        String detail = lastError == null ? "none attempted" : lastError.getMessage();
        throw new RouterException("all providers failed after " + attempts + " attempt(s), skipped "
                + skipped + " provider(s); last error: " + detail, lastError);
    }

    private void backoff(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RouterException("interrupted while backing off", e);
        }
    }

    public RouterMetrics metrics() {
        return metrics;
    }

    public UsageLedger ledger() {
        return ledger;
    }

    public LatencyTracker latencyTracker() {
        return latencyTracker;
    }

    public ResponseCache cache() {
        return cache;
    }

    public CircuitBreaker.State circuitState(String providerName) {
        return circuitBreaker.state(providerName);
    }

    public static final class Builder {

        private List<ProviderSpec> providers = List.of();
        private RoutingStrategy routingStrategy;
        private RetryPolicy retryPolicy;
        private CircuitBreaker circuitBreaker;
        private TokenBucketRateLimiter rateLimiter;
        private ResponseCache cache;
        private UsageLedger ledger;
        private RouterMetrics metrics;
        private LatencyTracker latencyTracker;
        private RouterClock clock;
        private Sleeper sleeper;

        private Builder() {
        }

        public Builder providers(ProviderSpec... specs) {
            this.providers = List.of(specs);
            return this;
        }

        public Builder providers(List<ProviderSpec> specs) {
            this.providers = List.copyOf(specs);
            return this;
        }

        public Builder routingStrategy(RoutingStrategy routingStrategy) {
            this.routingStrategy = routingStrategy;
            return this;
        }

        public Builder retryPolicy(RetryPolicy retryPolicy) {
            this.retryPolicy = retryPolicy;
            return this;
        }

        public Builder circuitBreaker(CircuitBreaker circuitBreaker) {
            this.circuitBreaker = circuitBreaker;
            return this;
        }

        public Builder rateLimiter(TokenBucketRateLimiter rateLimiter) {
            this.rateLimiter = rateLimiter;
            return this;
        }

        public Builder cache(ResponseCache cache) {
            this.cache = cache;
            return this;
        }

        public Builder ledger(UsageLedger ledger) {
            this.ledger = ledger;
            return this;
        }

        public Builder metrics(RouterMetrics metrics) {
            this.metrics = metrics;
            return this;
        }

        public Builder latencyTracker(LatencyTracker latencyTracker) {
            this.latencyTracker = latencyTracker;
            return this;
        }

        public Builder clock(RouterClock clock) {
            this.clock = clock;
            return this;
        }

        public Builder sleeper(Sleeper sleeper) {
            this.sleeper = sleeper;
            return this;
        }

        public LlmRouter build() {
            if (providers.isEmpty()) {
                throw new IllegalStateException("at least one provider is required");
            }
            Set<String> names = new HashSet<>();
            for (ProviderSpec spec : providers) {
                if (!names.add(spec.name())) {
                    throw new IllegalArgumentException("duplicate provider name: " + spec.name());
                }
            }
            RouterClock effectiveClock = clock != null ? clock : RouterClock.system();
            RoutingStrategy strategy = routingStrategy != null ? routingStrategy : new PriorityRoutingStrategy();
            RetryPolicy retries = retryPolicy != null ? retryPolicy : RetryPolicy.defaults();
            CircuitBreaker breaker = circuitBreaker != null ? circuitBreaker
                    : new CircuitBreaker(3, 30_000L, effectiveClock);
            TokenBucketRateLimiter limiter = rateLimiter != null ? rateLimiter
                    : new TokenBucketRateLimiter(60, 10.0, effectiveClock);
            ResponseCache responseCache = cache != null ? cache : new ResponseCache(256, 60_000L, effectiveClock);
            UsageLedger usageLedger = ledger != null ? ledger : new UsageLedger();
            RouterMetrics routerMetrics = metrics != null ? metrics : new RouterMetrics();
            LatencyTracker tracker = latencyTracker != null ? latencyTracker : new LatencyTracker();
            Sleeper effectiveSleeper = sleeper != null ? sleeper : Thread::sleep;
            return new LlmRouter(this, effectiveClock, strategy, retries, breaker, limiter, responseCache,
                    usageLedger, routerMetrics, tracker, effectiveSleeper);
        }
    }
}