package io.github.kaltist.llmrouter.gateway;

/** Injectable sleep for retry backoff. */
@FunctionalInterface
public interface Sleeper {

    void sleep(long millis) throws InterruptedException;
}