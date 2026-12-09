package com.bronx.ai.memory.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record UpsertMemoryRequest(
        @NotBlank(message = "memoryKey must not be blank")
        @Pattern(regexp = "^[a-zA-Z0-9._:-]{1,150}$", message = "invalid memoryKey format")
        String memoryKey,

        @NotBlank(message = "content must not be blank")
        @Size(max = 2000, message = "content must not exceed 2000 characters")
        String content,

        @DecimalMin("0.000") @DecimalMax("1.000")
        BigDecimal confidence,

        @Min(1) @Max(3650)
        Integer ttlDays
) {}
