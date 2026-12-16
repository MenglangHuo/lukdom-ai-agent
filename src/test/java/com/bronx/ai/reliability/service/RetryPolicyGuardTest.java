package com.bronx.ai.reliability.service;

import com.bronx.ai.tools.enums.ToolRiskLevel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.bronx.ai.reliability.config.ResilienceProperties;

class RetryPolicyGuardTest {

    @Test
    void retriesReadOnlyTransientFailuresAndCountsAttempts() {
        ResilienceProperties props = new ResilienceProperties(2, 1, 10, 50, 5, 30);
        CrmCircuitBreaker breaker = new CrmCircuitBreaker(props);
        RetryPolicyGuard guard = new RetryPolicyGuard(props, breaker);

        AtomicInteger calls = new AtomicInteger(0);
        RetryPolicyGuard.AttemptOutcome<String> outcome = guard.execute(
                "product",
                ToolRiskLevel.READ_ONLY,
                null,
                () -> {
                    if (calls.incrementAndGet() < 3) {
                        throw new RetryPolicyGuard.TransientFailureException("503", false, null);
                    }
                    return "ok";
                }
        );

        assertThat(outcome.value()).isEqualTo("ok");
        assertThat(outcome.retryCount()).isEqualTo(2);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void neverRetriesWriteWithoutIdempotencyKeyAndRetriesWriteWithKey() {
        ResilienceProperties props = new ResilienceProperties(2, 1, 10, 50, 10, 30);
        CrmCircuitBreaker breaker = new CrmCircuitBreaker(props);
        RetryPolicyGuard guard = new RetryPolicyGuard(props, breaker);

        AtomicInteger unsafeCalls = new AtomicInteger(0);
        assertThatThrownBy(() -> guard.execute(
                "order",
                ToolRiskLevel.HIGH_RISK_WRITE,
                null,
                () -> {
                    unsafeCalls.incrementAndGet();
                    throw new RetryPolicyGuard.TransientFailureException("timeout", true, null);
                }
        )).isInstanceOf(RetryPolicyGuard.ExhaustedTransientException.class);
        assertThat(unsafeCalls.get()).isEqualTo(1);

        AtomicInteger idempotentCalls = new AtomicInteger(0);
        RetryPolicyGuard.AttemptOutcome<String> writeOutcome = guard.execute(
                "order",
                ToolRiskLevel.HIGH_RISK_WRITE,
                "idem-123",
                () -> {
                    if (idempotentCalls.incrementAndGet() == 1) {
                        throw new RetryPolicyGuard.TransientFailureException("503", false, null);
                    }
                    return "created";
                }
        );
        assertThat(writeOutcome.value()).isEqualTo("created");
        assertThat(writeOutcome.retryCount()).isEqualTo(1);
    }
}
