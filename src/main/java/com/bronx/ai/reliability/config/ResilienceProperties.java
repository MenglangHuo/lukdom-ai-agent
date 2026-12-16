package com.bronx.ai.reliability.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Resilience configuration properties governing CRM tool retries and circuit breakers.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.resilience")
public record ResilienceProperties(
        @Min(0) @Max(5) int maxReadRetries,
        @Min(0) @Max(3) int maxIdempotentWriteRetries,
        @Min(10) long initialBackoffMs,
        @Min(50) long maxBackoffMs,
        @Min(1) int circuitFailureThreshold,
        @Min(1) int circuitOpenDurationSeconds
) {
    public ResilienceProperties {
        if (maxReadRetries < 0) maxReadRetries = 2;
        if (maxIdempotentWriteRetries < 0) maxIdempotentWriteRetries = 1;
        if (initialBackoffMs <= 0) initialBackoffMs = 150;
        if (maxBackoffMs < initialBackoffMs) maxBackoffMs = Math.max(1500, initialBackoffMs);
        if (circuitFailureThreshold <= 0) circuitFailureThreshold = 5;
        if (circuitOpenDurationSeconds <= 0) circuitOpenDurationSeconds = 30;
    }
}
