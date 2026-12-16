package com.bronx.ai.reliability.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import com.bronx.ai.reliability.config.ResilienceProperties;

class CrmCircuitBreakerTest {

    @Test
    void transitionsClosedToOpenToHalfOpenToClosed() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };

        ResilienceProperties props = new ResilienceProperties(2, 1, 10, 50, 2, 30);
        CrmCircuitBreaker breaker = CrmCircuitBreaker.withClock(props, clock);

        assertThat(breaker.currentState("order")).isEqualTo(CrmCircuitBreaker.State.CLOSED);
        assertThat(breaker.allowRequest("order")).isTrue();

        // 2 consecutive failures open the circuit
        breaker.recordTransientFailure("order");
        assertThat(breaker.currentState("order")).isEqualTo(CrmCircuitBreaker.State.CLOSED);
        breaker.recordTransientFailure("order");
        assertThat(breaker.currentState("order")).isEqualTo(CrmCircuitBreaker.State.OPEN);
        assertThat(breaker.allowRequest("order")).isFalse();

        // Advance clock past open duration -> HALF_OPEN allows one probe
        now.set(now.get().plusSeconds(31));
        assertThat(breaker.currentState("order")).isEqualTo(CrmCircuitBreaker.State.HALF_OPEN);
        assertThat(breaker.allowRequest("order")).isTrue();
        assertThat(breaker.allowRequest("order")).isFalse(); // concurrent probe blocked

        // Failed probe re-opens circuit
        breaker.recordTransientFailure("order");
        assertThat(breaker.currentState("order")).isEqualTo(CrmCircuitBreaker.State.OPEN);

        // Advance again -> probe succeeds -> CLOSED
        now.set(now.get().plusSeconds(31));
        assertThat(breaker.allowRequest("order")).isTrue();
        breaker.recordSuccess("order");
        assertThat(breaker.currentState("order")).isEqualTo(CrmCircuitBreaker.State.CLOSED);
    }
}
