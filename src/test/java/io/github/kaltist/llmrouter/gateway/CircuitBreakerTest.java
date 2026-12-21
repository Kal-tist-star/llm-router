package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import static io.github.kaltist.llmrouter.gateway.CircuitBreaker.State.CLOSED;
import static io.github.kaltist.llmrouter.gateway.CircuitBreaker.State.HALF_OPEN;
import static io.github.kaltist.llmrouter.gateway.CircuitBreaker.State.OPEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CircuitBreakerTest {

    private final MutableClock clock = new MutableClock(1_000);

    @Test
    void startsClosedAndAllowsCalls() {
        CircuitBreaker breaker = new CircuitBreaker(3, 1_000, clock);
        assertTrue(breaker.allow("a"));
        assertEquals(CLOSED, breaker.state("a"));
        assertEquals(CLOSED, breaker.state("never-seen"));
    }

    @Test
    void opensAfterThresholdConsecutiveFailures() {
        CircuitBreaker breaker = new CircuitBreaker(3, 1_000, clock);
        breaker.allow("a");
        breaker.onFailure("a");
        breaker.allow("a");
        breaker.onFailure("a");
        assertEquals(CLOSED, breaker.state("a"));
        breaker.allow("a");
        breaker.onFailure("a");
        assertEquals(OPEN, breaker.state("a"));
        assertFalse(breaker.allow("a"));
    }

    @Test
    void successResetsFailureCount() {
        CircuitBreaker breaker = new CircuitBreaker(3, 1_000, clock);
        breaker.allow("a");
        breaker.onFailure("a");
        breaker.onFailure("a");
        breaker.onSuccess("a");
        breaker.onFailure("a");
        breaker.onFailure("a");
        assertEquals(CLOSED, breaker.state("a"));
        assertTrue(breaker.allow("a"));
    }

    @Test
    void halfOpenAllowsSingleProbeAfterOpenDuration() {
        CircuitBreaker breaker = new CircuitBreaker(1, 1_000, clock);
        breaker.allow("a");
        breaker.onFailure("a");
        clock.advance(999);
        assertFalse(breaker.allow("a"));
        clock.advance(1);
        assertTrue(breaker.allow("a"));
        assertEquals(HALF_OPEN, breaker.state("a"));
        assertFalse(breaker.allow("a"));
        assertFalse(breaker.allow("a"));
    }

    @Test
    void probeSuccessClosesCircuit() {
        CircuitBreaker breaker = new CircuitBreaker(1, 1_000, clock);
        breaker.allow("a");
        breaker.onFailure("a");
        clock.advance(1_000);
        assertTrue(breaker.allow("a"));
        breaker.onSuccess("a");
        assertEquals(CLOSED, breaker.state("a"));
        assertTrue(breaker.allow("a"));
    }

    @Test
    void probeFailureReopensForAnotherDuration() {
        CircuitBreaker breaker = new CircuitBreaker(1, 1_000, clock);
        breaker.allow("a");
        breaker.onFailure("a");
        clock.advance(1_000);
        assertTrue(breaker.allow("a"));
        breaker.onFailure("a");
        assertEquals(OPEN, breaker.state("a"));
        assertFalse(breaker.allow("a"));
        clock.advance(1_000);
        assertTrue(breaker.allow("a"));
    }

    @Test
    void providerStatesAreIsolated() {
        CircuitBreaker breaker = new CircuitBreaker(1, 1_000, clock);
        breaker.allow("a");
        breaker.onFailure("a");
        assertEquals(OPEN, breaker.state("a"));
        assertEquals(CLOSED, breaker.state("b"));
        assertTrue(breaker.allow("b"));
    }
}