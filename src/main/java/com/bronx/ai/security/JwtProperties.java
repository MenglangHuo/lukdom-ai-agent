package com.bronx.ai.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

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
        String rsaPublicKeyBase64,  // Base64-encoded RS256 public key (PEM, header/footer stripped)
        String issuer,              // expected iss claim e.g. "bronx-crm"
        long clockSkewSeconds       // tolerated clock skew, default 30
) {
    public JwtProperties {
        if (clockSkewSeconds <= 0) clockSkewSeconds = 30;
    }
}
