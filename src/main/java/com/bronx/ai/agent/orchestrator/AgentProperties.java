package com.bronx.ai.agent.orchestrator;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "bronx.ai.agent")
public record AgentProperties(
        @Min(1) @Max(20) int maxToolIterations,
        @Min(5) @Max(86400) int recoveryStaleSeconds,
        boolean includeRagByDefault
) {
    public AgentProperties {
        if (maxToolIterations <= 0) maxToolIterations = 6;
        if (recoveryStaleSeconds <= 0) recoveryStaleSeconds = 120;
    }
}
