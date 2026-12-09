package com.bronx.ai.memory.service;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "bronx.ai.memory")
public record MemoryProperties(
        @Min(1) @Max(50) int maxHistoryMessages,
        @Min(2) @Max(200) int summaryTriggerMessages,
        @Min(1) @Max(3650) int defaultPreferenceTtlDays,
        @Min(1) @Max(50) int maxActiveMemoriesPerPrompt
) {
    public MemoryProperties {
        if (maxHistoryMessages <= 0) maxHistoryMessages = 10;
        if (summaryTriggerMessages <= 0) summaryTriggerMessages = 16;
        if (defaultPreferenceTtlDays <= 0) defaultPreferenceTtlDays = 90;
        if (maxActiveMemoriesPerPrompt <= 0) maxActiveMemoriesPerPrompt = 12;
    }
}
