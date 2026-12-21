package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.LlmRouterException;

/** Raised when every candidate provider failed or was skipped. */
public class RouterException extends LlmRouterException {

    public RouterException(String message) {
        super(message);
    }

    public RouterException(String message, Throwable cause) {
        super(message, cause);
    }
}