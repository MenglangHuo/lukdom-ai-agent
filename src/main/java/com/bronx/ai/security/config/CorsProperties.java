package com.bronx.ai.security.config;

import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configurable CORS policy for {@code crm-dashboard} and authorized browser clients under
 * {@code bronx.ai.security.cors}.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.security.cors")
public record CorsProperties(
        boolean enabled,
        List<String> allowedOrigins,
        List<String> allowedMethods,
        List<String> allowedHeaders,
        List<String> exposedHeaders,
        boolean allowCredentials,
        @Min(0) long maxAgeSeconds) {

    public CorsProperties {
        allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
        allowedMethods =
                (allowedMethods == null || allowedMethods.isEmpty())
                        ? List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                        : List.copyOf(allowedMethods);
        allowedHeaders =
                (allowedHeaders == null || allowedHeaders.isEmpty())
                        ? List.of(
                                "Authorization",
                                "Content-Type",
                                "Idempotency-Key",
                                "X-Company-Id",
                                "X-Trace-Id",
                                "traceparent")
                        : List.copyOf(allowedHeaders);
        exposedHeaders =
                (exposedHeaders == null || exposedHeaders.isEmpty())
                        ? List.of("X-Trace-Id", "traceparent", "Location")
                        : List.copyOf(exposedHeaders);
        if (maxAgeSeconds <= 0) {
            maxAgeSeconds = 3600L;
        }
    }
}
