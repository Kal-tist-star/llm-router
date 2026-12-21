package io.github.kaltist.llmrouter.gateway;

/**
 * Per-provider retry policy. Only failures marked retryable by the provider adapter are retried;
 * once attempts are exhausted the router fails over to the next provider.
 */
public record RetryPolicy(int maxAttempts, long initialBackoffMs) {

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        if (initialBackoffMs < 0) {
            throw new IllegalArgumentException("initialBackoffMs must be non-negative");
        }
    }

    public static RetryPolicy defaults() {
        return new RetryPolicy(2, 100);
    }

    /** Linear backoff: initialBackoffMs * attemptNumber. */
    public long backoffMs(int attemptNumber) {
        return initialBackoffMs * attemptNumber;
    }
}