package io.github.kaltist.llmrouter.testsupport;

import io.github.kaltist.llmrouter.gateway.RouterClock;

public final class MutableClock implements RouterClock {

    private long now;

    public MutableClock(long startMillis) {
        this.now = startMillis;
    }

    @Override
    public long nowMillis() {
        return now;
    }

    public void advance(long millis) {
        this.now += millis;
    }
}