package io.github.kaltist.llmrouter.gateway;

/** Injectable millisecond clock so rate limiting, caching and circuit breaking are testable. */
@FunctionalInterface
public interface RouterClock {

    long nowMillis();

    static RouterClock system() {
        return System::currentTimeMillis;
    }
}