package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.LlmRouterException;

public class RateLimitExceededException extends LlmRouterException {

    private final String tenant;

    public RateLimitExceededException(String tenant) {
        super("rate limit exceeded for tenant '" + tenant + "'");
        this.tenant = tenant;
    }

    public String tenant() {
        return tenant;
    }
}