package com.bronx.ai.security.filter;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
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
import java.util.Map;
import java.util.Set;
import com.bronx.ai.security.config.JwtProperties;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.context.CallerTokenHolder;
import com.bronx.ai.security.handler.ProblemSecurityHandler;
import com.bronx.ai.security.service.TokenRevocationService;

/**
 * Stateless RSA JWT authentication filter aligned with Bronx CRM access tokens.
 *
 * <p>Supports RS256/RS384/RS512 signatures, validates {@code exp}, optional {@code nbf},
 * {@code iss}, {@code tokenUse}, and {@code token_version} revocation, and extracts
 * {@code companyId}, {@code sub}, {@code email}, {@code clientIp}, and
 * {@code authorities} / {@code permissions}.</p>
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
    private final TokenRevocationService tokenRevocationService;
    private final AuditLogService auditLogService;
    private final RSAPublicKey rsaPublicKey;
    private final Clock clock;

    public BronxJwtAuthFilter(JwtProperties jwtProperties) {
        this(jwtProperties, null, null, Clock.systemUTC());
    }

    public BronxJwtAuthFilter(
            JwtProperties jwtProperties,
            TokenRevocationService tokenRevocationService,
            AuditLogService auditLogService) {
        this(jwtProperties, tokenRevocationService, auditLogService, Clock.systemUTC());
    }

    BronxJwtAuthFilter(
            JwtProperties jwtProperties,
            TokenRevocationService tokenRevocationService,
            AuditLogService auditLogService,
            Clock clock) {
        this.jwtProperties = jwtProperties;
        this.tokenRevocationService = tokenRevocationService;
        this.auditLogService = auditLogService;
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
            // Fail closed: clear any context and let Spring Security reject protected routes with 401.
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

        String clientIp = resolveClientIp(request);
        String companyHeader = request.getHeader("X-Company-Id");
        com.bronx.ai.observability.dto.CorrelationContext previousCorrelation = null;
        try {
            TenantContext tenantContext = verifyAndExtract(rawToken, clientIp, companyHeader);
            // Bind verified tenant/user, raw caller JWT (for outbound CRM calls), and MDC trace context.
            TenantContextHolder.set(tenantContext);
            CallerTokenHolder.set(rawToken);
            previousCorrelation = com.bronx.ai.observability.context.CorrelationContextHolder
                    .bindTenant(tenantContext.companyId(), tenantContext.userId());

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
            // Clear contexts on invalid/expired/revoked JWT so ProblemSecurityHandler returns 401.
            log.warn("JWT authentication failed: {}", ex.getMessage());
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
            CallerTokenHolder.clear();
            filterChain.doFilter(request, response);
        } finally {
            // Always clear ThreadLocals before returning the servlet thread to Tomcat's pool.
            com.bronx.ai.observability.context.CorrelationContextHolder.restore(previousCorrelation);
            TenantContextHolder.clear();
            CallerTokenHolder.clear();
        }
    }

    private TenantContext verifyAndExtract(String rawToken, String clientIp, String companyHeader)
            throws JwtAuthenticationException {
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

        Set<String> permissions = extractPermissions(claims);
        boolean systemAdmin = hasSystemAdminAuthority(permissions);
        Long jwtCompanyId = extractOptionalCompanyId(claims);
        long companyId;
        if (jwtCompanyId != null) {
            // Tenant-bound users are strictly locked to their JWT companyId; ignore X-Company-Id.
            companyId = jwtCompanyId;
        } else if (systemAdmin) {
            companyId = parsePositiveCompanyHeader(companyHeader);
        } else {
            throw new JwtAuthenticationException("JWT missing companyId claim");
        }

        long userId = extractUserId(claims.getSubject());
        Integer tokenVersion = extractOptionalInteger(claims, "tokenVersion", "token_version", "stamp");
        boolean revoked = false;
        if (tokenRevocationService != null) {
            revoked = (jwtCompanyId == null && systemAdmin)
                    ? tokenRevocationService.isTokenRevokedForSystemAdmin(userId, tokenVersion)
                    : tokenRevocationService.isTokenRevoked(companyId, userId, tokenVersion);
        }
        if (revoked) {
            if (auditLogService != null) {
                auditLogService.recordEvent(
                        companyId,
                        userId,
                        null,
                        "TOKEN_REVOKED",
                        "jwt_session",
                        String.valueOf(userId),
                        AuditOutcome.DENIED,
                        clientIp,
                        Map.of("jwtTokenVersion", tokenVersion != null ? tokenVersion : -1));
            }
            throw new JwtAuthenticationException("JWT token has been revoked");
        }

        String email = extractOptionalString(claims, "email");

        return new TenantContext(companyId, userId, email, permissions, tokenVersion, clientIp);
    }

    private static Integer extractOptionalInteger(JWTClaimsSet claims, String... claimNames) {
        for (String name : claimNames) {
            Object raw = claims.getClaim(name);
            if (raw instanceof Number number) {
                return number.intValue();
            }
        }
        return null;
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).strip();
        }
        return request.getRemoteAddr();
    }

    private static boolean hasSystemAdminAuthority(Set<String> permissions) {
        for (String perm : permissions) {
            if ("ROLE_SYSTEM_ADMIN".equalsIgnoreCase(perm) || "SYSTEM_ADMIN".equalsIgnoreCase(perm)) {
                return true;
            }
        }
        return false;
    }

    private static Long extractOptionalCompanyId(JWTClaimsSet claims) throws JwtAuthenticationException {
        Object raw = claims.getClaim("companyId");
        if (raw == null) {
            raw = claims.getClaim("company_id");
        }
        if (raw == null) {
            return null;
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

    private static long parsePositiveCompanyHeader(String headerValue) throws JwtAuthenticationException {
        if (headerValue == null || headerValue.isBlank()) {
            throw new JwtAuthenticationException("X-Company-Id header is required for SYSTEM_ADMIN requests");
        }
        try {
            long parsed = Long.parseLong(headerValue.strip());
            if (parsed <= 0) {
                throw new JwtAuthenticationException("X-Company-Id header must be positive");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new JwtAuthenticationException("X-Company-Id header must be a valid positive number");
        }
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
