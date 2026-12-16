package com.bronx.ai.security.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * RS256 JWT configuration properties.
 * Bound from prefix {@code bronx.ai.security.jwt}.
 *
 * <p>Example {@code application.yml}:
 * <pre>
 * bronx:
 *   ai:
 *     security:
 *       jwt:
 *         rsa-public-key-base64: "MIIBIjANBg..."
 *         issuer: "bronx-crm"
 *         clock-skew-seconds: 30
 * </pre>
 */
@ConfigurationProperties(prefix = "bronx.ai.security.jwt")
public record JwtProperties(
        String rsaPublicKeyBase64,      // Base64-encoded RS256 public key (PEM, header/footer stripped)
        String issuer,                  // expected iss claim e.g. "bronx-crm"
        long clockSkewSeconds,          // tolerated clock skew, default 30
        boolean enforceTokenVersion,    // reject tokens missing or behind current user token_version
        long tokenVersionCacheSeconds   // Redis TTL for cached token_version lookups
) {
    @ConstructorBinding
    public JwtProperties {
        if (clockSkewSeconds <= 0) {
            clockSkewSeconds = 30;
        }
        if (tokenVersionCacheSeconds <= 0) {
            tokenVersionCacheSeconds = 60;
        }
    }

    public JwtProperties(String rsaPublicKeyBase64, String issuer, long clockSkewSeconds) {
        this(rsaPublicKeyBase64, issuer, clockSkewSeconds, false, 60);
    }
}
