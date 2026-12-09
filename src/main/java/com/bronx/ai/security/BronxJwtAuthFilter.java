package com.bronx.ai.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Stateless RSA JWT authentication filter aligned with Bronx CRM access tokens.
 *
 * <p>Supports RS256/RS384/RS512 signatures, validates {@code exp}, optional {@code nbf},
 * {@code iss}, and {@code tokenUse} (if present, must be {@code "access"}), and extracts
 * {@code companyId} (or {@code company_id}), {@code sub} (supporting both numeric user IDs
 * and Bronx CRM {@code "<userId>:<userType>"} subjects), {@code email}, and
 * {@code authorities} / {@code permissions}.
 *
 * <p>If no RSA public key is configured, the filter remains fail-closed and rejects all
 * Bearer tokens while still allowing unauthenticated actuator health probes to boot.
 */
public class BronxJwtAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(BronxJwtAuthFilter.class);
    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<JWSAlgorithm> ALLOWED_ALGORITHMS = Set.of(
            JWSAlgorithm.RS256,
            JWSAlgorithm.RS384,
            JWSAlgorithm.RS512
    );

    private final JwtProperties jwtProperties;
    private final RSAPublicKey rsaPublicKey;
    private final Clock clock;

    public BronxJwtAuthFilter(JwtProperties jwtProperties) {
        this(jwtProperties, Clock.systemUTC());
    }

    BronxJwtAuthFilter(JwtProperties jwtProperties, Clock clock) {
        this.jwtProperties = jwtProperties;
        this.clock = clock;
        this.rsaPublicKey = loadOptionalPublicKey(jwtProperties.rsaPublicKeyBase64());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String authHeader = request.getHeader(AUTHORIZATION_HEADER);
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (rsaPublicKey == null) {
            log.warn("Rejecting Bearer token because bronx.ai.security.jwt.rsa-public-key-base64 is not configured");
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
            filterChain.doFilter(request, response);
            return;
        }

        String rawToken = authHeader.substring(BEARER_PREFIX.length()).strip();
        if (rawToken.isEmpty()) {
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
            filterChain.doFilter(request, response);
            return;
        }

        try {
            TenantContext tenantContext = verifyAndExtract(rawToken);
            TenantContextHolder.set(tenantContext);
            CallerTokenHolder.set(rawToken);

            Set<SimpleGrantedAuthority> authorities = new HashSet<>();
            for (String perm : tenantContext.permissions()) {
                authorities.add(new SimpleGrantedAuthority(perm));
            }

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(tenantContext, null, authorities);
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

            SecurityContextHolder.getContext().setAuthentication(authentication);
            filterChain.doFilter(request, response);
        } catch (JwtAuthenticationException ex) {
            log.warn("JWT authentication failed: {}", ex.getMessage());
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
            CallerTokenHolder.clear();
            filterChain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
            CallerTokenHolder.clear();
        }
    }

    private TenantContext verifyAndExtract(String rawToken) throws JwtAuthenticationException {
        SignedJWT signedJWT;
        try {
            signedJWT = SignedJWT.parse(rawToken);
        } catch (ParseException e) {
            throw new JwtAuthenticationException("Malformed JWT token");
        }

        JWSAlgorithm algorithm = signedJWT.getHeader().getAlgorithm();
        if (algorithm == null || !ALLOWED_ALGORITHMS.contains(algorithm)) {
            throw new JwtAuthenticationException("Unsupported JWT signing algorithm");
        }

        try {
            JWSVerifier verifier = new RSASSAVerifier(rsaPublicKey);
            if (!signedJWT.verify(verifier)) {
                throw new JwtAuthenticationException("JWT signature verification failed");
            }
        } catch (JOSEException e) {
            throw new JwtAuthenticationException("JWT signature verification error");
        }

        JWTClaimsSet claims;
        try {
            claims = signedJWT.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new JwtAuthenticationException("Failed to parse JWT claims");
        }

        Instant now = clock.instant();
        long skewSeconds = jwtProperties.clockSkewSeconds();

        Date expiration = claims.getExpirationTime();
        if (expiration == null) {
            throw new JwtAuthenticationException("JWT missing exp claim");
        }
        if (now.isAfter(expiration.toInstant().plusSeconds(skewSeconds))) {
            throw new JwtAuthenticationException("JWT has expired");
        }

        Date notBefore = claims.getNotBeforeTime();
        if (notBefore != null && now.isBefore(notBefore.toInstant().minusSeconds(skewSeconds))) {
            throw new JwtAuthenticationException("JWT not yet valid");
        }

        if (jwtProperties.issuer() != null && !jwtProperties.issuer().isBlank()) {
            String issuer = claims.getIssuer();
            if (!jwtProperties.issuer().equals(issuer)) {
                throw new JwtAuthenticationException("JWT issuer mismatch");
            }
        }

        String tokenUse = extractOptionalString(claims, "tokenUse");
        if (tokenUse != null && !"access".equals(tokenUse)) {
            throw new JwtAuthenticationException("Invalid tokenUse claim");
        }

        long companyId = extractCompanyId(claims);
        long userId = extractUserId(claims.getSubject());
        String email = extractOptionalString(claims, "email");
        Set<String> permissions = extractPermissions(claims);

        return new TenantContext(companyId, userId, email, permissions);
    }

    private static long extractCompanyId(JWTClaimsSet claims) throws JwtAuthenticationException {
        Object raw = claims.getClaim("companyId");
        if (raw == null) {
            raw = claims.getClaim("company_id");
        }
        if (raw == null) {
            throw new JwtAuthenticationException("JWT missing companyId claim");
        }
        long companyId;
        if (raw instanceof Number number) {
            companyId = number.longValue();
        } else {
            throw new JwtAuthenticationException("JWT companyId claim has unexpected type");
        }
        if (companyId <= 0) {
            throw new JwtAuthenticationException("JWT companyId must be positive");
        }
        return companyId;
    }

    private static long extractUserId(String subject) throws JwtAuthenticationException {
        if (subject == null || subject.isBlank()) {
            throw new JwtAuthenticationException("JWT missing sub claim");
        }
        String rawUserId = subject.contains(":") ? subject.split(":", 2)[0] : subject;
        try {
            long userId = Long.parseLong(rawUserId);
            if (userId <= 0) {
                throw new JwtAuthenticationException("JWT sub userId must be positive");
            }
            return userId;
        } catch (NumberFormatException e) {
            throw new JwtAuthenticationException("JWT sub claim does not contain a valid numeric userId");
        }
    }

    private static String extractOptionalString(JWTClaimsSet claims, String claimName) {
        try {
            return claims.getStringClaim(claimName);
        } catch (ParseException e) {
            return null;
        }
    }

    private Set<String> extractPermissions(JWTClaimsSet claims) {
        Set<String> merged = new HashSet<>();
        addStringListClaim(claims, "authorities", merged);
        addStringListClaim(claims, "permissions", merged);
        return merged.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(merged);
    }

    private void addStringListClaim(JWTClaimsSet claims, String claimName, Set<String> target) {
        try {
            List<String> values = claims.getStringListClaim(claimName);
            if (values != null) {
                target.addAll(values);
            }
        } catch (ParseException e) {
            log.debug("JWT {} claim could not be parsed as string list", claimName);
        }
    }

    private static RSAPublicKey loadOptionalPublicKey(String base64EncodedKey) {
        if (base64EncodedKey == null || base64EncodedKey.isBlank()) {
            log.warn("bronx.ai.security.jwt.rsa-public-key-base64 is empty; JWT authentication will fail-closed until configured");
            return null;
        }
        try {
            String normalized = base64EncodedKey
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s+", "");
            byte[] keyBytes = Base64.getDecoder().decode(normalized);
            X509EncodedKeySpec keySpec = new X509EncodedKeySpec(keyBytes);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            return (RSAPublicKey) keyFactory.generatePublic(keySpec);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to load RSA public key from bronx.ai.security.jwt.rsa-public-key-base64", e);
        }
    }

    private static final class JwtAuthenticationException extends Exception {
        JwtAuthenticationException(String message) {
            super(message);
        }
    }
}
