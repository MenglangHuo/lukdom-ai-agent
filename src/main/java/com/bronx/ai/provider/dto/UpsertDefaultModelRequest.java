package com.bronx.ai.provider.dto;

import com.bronx.ai.provider.entity.AiModelConfig.ModelPurpose;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Request payload for assigning the active default chat or embedding model for a tenant
 * (or platform-wide when {@code platformDefault = true} by a {@code SYSTEM_ADMIN}).
 */
public record UpsertDefaultModelRequest(
        @NotNull ProviderType provider,
        @NotBlank @Size(max = 150) String modelName,
        @NotNull ModelPurpose purpose,
        @Min(1) @Max(64000) Integer maxTokens,
        @DecimalMin("0.00") @DecimalMax("2.00") BigDecimal temperature,
        boolean platformDefault
) {}
