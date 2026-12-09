package com.bronx.ai.tools.client;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "bronx.ai.crm")
public record CrmClientProperties(
        @NotBlank String baseUrl,
        @Min(500) int connectTimeoutMs,
        @Min(1000) int readTimeoutMs
) {
}
