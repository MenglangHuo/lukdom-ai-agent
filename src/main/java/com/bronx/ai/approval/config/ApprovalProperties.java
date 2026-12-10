package com.bronx.ai.approval.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration properties governing risk classification, confidence thresholds, and
 * human-in-the-loop approval TTLs under {@code bronx.ai.approval}.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.approval")
public record ApprovalProperties(
        boolean enabled,
        @Min(1) @Max(10080) int defaultTtlMinutes,
        @Min(1) @Max(100000) int highRiskOrderQuantityThreshold,
        boolean requireApprovalForAllHighRiskWrites,
        boolean requireApprovalForFinancialMutations,
        @DecimalMin("0.0") @DecimalMax("1.0") double minConfidenceScore,
        @Min(1000) @Max(3600000) long expirationSweepMs
) {
    public ApprovalProperties {
        if (defaultTtlMinutes <= 0) defaultTtlMinutes = 60;
        if (highRiskOrderQuantityThreshold <= 0) highRiskOrderQuantityThreshold = 10;
        if (minConfidenceScore <= 0.0d) minConfidenceScore = 0.70d;
        if (expirationSweepMs <= 0L) expirationSweepMs = 60_000L;
    }
}
