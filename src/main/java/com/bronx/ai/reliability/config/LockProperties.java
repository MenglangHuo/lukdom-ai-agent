package com.bronx.ai.reliability.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration properties governing distributed Redis coordination locks and TTL bounds
 * under {@code bronx.ai.lock}.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.lock")
public record LockProperties(
        boolean enabled,
        @Min(500) @Max(300_000) long runLockTtlMs,
        @Min(500) @Max(120_000) long resourceLockTtlMs,
        @Min(500) @Max(120_000) long idempotencyLockTtlMs,
        boolean localFallbackEnabled
) {
    public LockProperties {
        if (runLockTtlMs <= 0) {
            runLockTtlMs = 60_000L;
        }
        if (resourceLockTtlMs <= 0) {
            resourceLockTtlMs = 15_000L;
        }
        if (idempotencyLockTtlMs <= 0) {
            idempotencyLockTtlMs = 15_000L;
        }
    }
}
