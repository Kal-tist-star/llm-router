package io.github.kaltist.llmrouter.provider;

import io.github.kaltist.llmrouter.core.LlmRouterException;

/** Failure raised by a provider adapter. {@code retryable} decides whether the router may retry. */
public class ProviderException extends LlmRouterException {

    private final boolean retryable;

    public ProviderException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    public ProviderException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}