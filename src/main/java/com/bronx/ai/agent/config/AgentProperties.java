package com.bronx.ai.agent.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "bronx.ai.agent")
public record AgentProperties(
        @Min(1) @Max(20) int maxToolIterations,
        @Min(5) @Max(86400) int recoveryStaleSeconds,
        boolean includeRagByDefault,
        @Min(1000) @Max(300000) long streamTimeoutMs
) {
    @ConstructorBinding
    public AgentProperties {
        if (maxToolIterations <= 0) maxToolIterations = 6;
        if (recoveryStaleSeconds <= 0) recoveryStaleSeconds = 120;
        if (streamTimeoutMs <= 0) streamTimeoutMs = 60_000L;
    }

    public AgentProperties(
            int maxToolIterations,
            int recoveryStaleSeconds,
            boolean includeRagByDefault
    ) {
        this(maxToolIterations, recoveryStaleSeconds, includeRagByDefault, 60_000L);
    }
}
