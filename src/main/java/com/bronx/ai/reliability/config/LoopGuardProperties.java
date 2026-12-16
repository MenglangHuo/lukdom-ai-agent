package com.bronx.ai.reliability.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

/**
 * Execution safety budgets bound from {@code bronx.ai.guard} to prevent runaway agent loops.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.guard")
public record LoopGuardProperties(
        @Min(1) @Max(50) int maxToolCallsPerRun,
        @Min(1) @Max(10) int maxDuplicateCalls,
        @Min(100) @Max(2_000_000) int maxTokenBudgetPerRun,
        @Min(1) @Max(600) int maxRunDurationSeconds) {

    @ConstructorBinding
    public LoopGuardProperties {
        if (maxToolCallsPerRun <= 0) {
            maxToolCallsPerRun = 12;
        }
        if (maxDuplicateCalls <= 0) {
            maxDuplicateCalls = 2;
        }
        if (maxTokenBudgetPerRun <= 0) {
            maxTokenBudgetPerRun = 64_000;
        }
        if (maxRunDurationSeconds <= 0) {
            maxRunDurationSeconds = 60;
        }
    }
}
