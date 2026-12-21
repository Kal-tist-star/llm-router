package io.github.kaltist.llmrouter.core;

/** Base type for all failures raised by the router. */
public class LlmRouterException extends RuntimeException {

    public LlmRouterException(String message) {
        super(message);
    }

    public LlmRouterException(String message, Throwable cause) {
        super(message, cause);
    }
}