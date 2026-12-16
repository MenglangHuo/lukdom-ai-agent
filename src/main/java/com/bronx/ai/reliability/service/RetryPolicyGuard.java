package com.bronx.ai.reliability.service;

import com.bronx.ai.tools.enums.ToolRiskLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import com.bronx.ai.reliability.config.ResilienceProperties;

/**
 * Executes CRM tool calls with bounded exponential backoff retries and circuit breaking.
 *
 * <p>Retries are permitted ONLY on transient failures and ONLY for {@code READ_ONLY}
 * tools or writes carrying an explicit {@code idempotencyKey}.</p>
 */
@Component
public class RetryPolicyGuard {

    private static final Logger log = LoggerFactory.getLogger(RetryPolicyGuard.class);

    private final ResilienceProperties properties;
    private final CrmCircuitBreaker circuitBreaker;

    public RetryPolicyGuard(ResilienceProperties properties, CrmCircuitBreaker circuitBreaker) {
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
    }

    public record AttemptOutcome<T>(T value, int retryCount) {}

    public <T> AttemptOutcome<T> execute(
            String domainKey,
            ToolRiskLevel riskLevel,
            String idempotencyKey,
            Supplier<T> action
    ) {
        int maxRetries = resolveAllowedRetries(riskLevel, idempotencyKey);
        int attempt = 0;

        while (true) {
            if (!circuitBreaker.allowRequest(domainKey)) {
                throw new CircuitOpenException(
                        "CRM circuit breaker is OPEN for domain '" + domainKey + "'; failing fast");
            }

            try {
                T result = action.get();
                circuitBreaker.recordSuccess(domainKey);
                return new AttemptOutcome<>(result, attempt);
            } catch (TransientFailureException ex) {
                circuitBreaker.recordTransientFailure(domainKey);
                if (attempt >= maxRetries) {
                    throw new ExhaustedTransientException(ex.getMessage(), ex.isTimeout(), attempt, ex);
                }
                attempt++;
                long backoff = computeBackoffMs(attempt);
                log.atWarn()
                        .addKeyValue("domain", domainKey)
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("backoffMs", backoff)
                        .log("Transient CRM error; retrying safely");
                sleepBackoff(backoff);
            }
        }
    }

    int resolveAllowedRetries(ToolRiskLevel riskLevel, String idempotencyKey) {
        if (riskLevel == ToolRiskLevel.READ_ONLY) {
            return properties.maxReadRetries();
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            return properties.maxIdempotentWriteRetries();
        }
        return 0;
    }

    private long computeBackoffMs(int retryAttempt) {
        long base = properties.initialBackoffMs() * (1L << Math.min(retryAttempt - 1, 10));
        long capped = Math.min(base, properties.maxBackoffMs());
        long jitter = ThreadLocalRandom.current().nextLong(0, Math.max(10L, capped / 4));
        return Math.min(capped + jitter, properties.maxBackoffMs());
    }

    private static void sleepBackoff(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during retry backoff", ex);
        }
    }

    public static final class CircuitOpenException extends RuntimeException {
        public CircuitOpenException(String message) {
            super(message);
        }
    }

    public static final class TransientFailureException extends RuntimeException {
        private final boolean timeout;

        public TransientFailureException(String message, boolean timeout, Throwable cause) {
            super(message, cause);
            this.timeout = timeout;
        }

        public boolean isTimeout() {
            return timeout;
        }
    }

    public static final class ExhaustedTransientException extends RuntimeException {
        private final boolean timeout;
        private final int retryCount;

        public ExhaustedTransientException(String message, boolean timeout, int retryCount, Throwable cause) {
            super(message, cause);
            this.timeout = timeout;
            this.retryCount = retryCount;
        }

        public boolean isTimeout() {
            return timeout;
        }

        public int getRetryCount() {
            return retryCount;
        }
    }
}
