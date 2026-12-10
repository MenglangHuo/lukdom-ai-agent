package com.bronx.ai.evaluation.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration settings for automated failure-mode evaluation dataset execution and pass gates.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.evaluation")
public record EvaluationProperties(
        @NotBlank String defaultDataset,
        @DecimalMin("0.0000") @DecimalMax("1.0000") BigDecimal passThreshold,
        @Min(1) @Max(500) int maxCasesPerRun) {}
