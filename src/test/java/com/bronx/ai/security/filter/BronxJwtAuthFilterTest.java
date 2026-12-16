package com.bronx.ai.security.filter;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.bronx.ai.security.config.JwtProperties;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.service.TokenRevocationService;

class BronxJwtAuthFilterTest {

    private static KeyPair keyPair;
    private static String publicKeyBase64;

    @BeforeAll
    static void initKeyPair() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        keyPair = gen.generateKeyPair();
        publicKeyBase64 = Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    @Test
    void authenticatesCrmStyleRs512TokenAndClearsTenantContextAfterChain() throws Exception {
        BronxJwtAuthFilter filter = new BronxJwtAuthFilter(
                new JwtProperties(publicKeyBase64, "bronx-crm", 30));

        String token = signRsaToken(
                JWSAlgorithm.RS512,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("42:USER")
                        .claim("companyId", 101L)
                        .claim("tokenUse", "access")
                        .claim("authorities", List.of("ORDER:READ", "DOCUMENT:WRITE"))
                        .claim("email", "ops@acme.test")
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/documents");
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse res = new MockHttpServletResponse();

        AtomicReference<TenantContext> seenInsideChain = new AtomicReference<>();
        AtomicReference<Authentication> seenAuth = new AtomicReference<>();

        FilterChain chain = (request, response) -> {
            seenInsideChain.set(TenantContextHolder.get());
            seenAuth.set(SecurityContextHolder.getContext().getAuthentication());
        };

        filter.doFilter(req, res, chain);

        assertThat(seenInsideChain.get()).isNotNull();
        assertThat(seenInsideChain.get().companyId()).isEqualTo(101L);
        assertThat(seenInsideChain.get().userId()).isEqualTo(42L);
        assertThat(seenInsideChain.get().hasPermission("ORDER:READ")).isTrue();
        assertThat(seenAuth.get()).isNotNull();
        assertThat(TenantContextHolder.isPresent()).isFalse();
    }

    @Test
    void rejectsExpiredRefreshOrHmacTokens() throws Exception {
        BronxJwtAuthFilter filter = new BronxJwtAuthFilter(
                new JwtProperties(publicKeyBase64, "bronx-crm", 5));

        String expired = signRsaToken(
                JWSAlgorithm.RS256,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("42")
                        .claim("company_id", 101L)
                        .expirationTime(Date.from(Instant.now().minusSeconds(120)))
                        .build()
        );
        String refreshToken = signRsaToken(
                JWSAlgorithm.RS256,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("42")
                        .claim("companyId", 101L)
                        .claim("tokenUse", "refresh")
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );

        SignedJWT hmacJwt = new SignedJWT(
                new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("42")
                        .claim("companyId", 101L)
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );
        hmacJwt.sign(new MACSigner("01234567890123456789012345678901"));

        for (String badToken : List.of(expired, refreshToken, hmacJwt.serialize())) {
            SecurityContextHolder.clearContext();
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/documents");
            req.addHeader("Authorization", "Bearer " + badToken);
            filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> {
                assertThat(TenantContextHolder.isPresent()).isFalse();
                assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            });
        }
    }

    @Test
    void failsClosedWhenPublicKeyIsNotConfigured() throws Exception {
        BronxJwtAuthFilter filter = new BronxJwtAuthFilter(
                new JwtProperties("", "bronx-crm", 30));

        String token = signRsaToken(
                JWSAlgorithm.RS256,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("1")
                        .claim("companyId", 1L)
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/documents");
        req.addHeader("Authorization", "Bearer " + token);
        filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> {
            assertThat(TenantContextHolder.isPresent()).isFalse();
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        });
    }

    @Test
    void rejectsRevokedTokenVersionAndExtractsClientIp() throws Exception {
        TokenRevocationService revocationService = mock(TokenRevocationService.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        BronxJwtAuthFilter filter = new BronxJwtAuthFilter(
                new JwtProperties(publicKeyBase64, "bronx-crm", 30, true, 60),
                revocationService,
                auditLogService);

        String revokedToken = signRsaToken(
                JWSAlgorithm.RS512,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("42:EMPLOYEE")
                        .claim("companyId", 101L)
                        .claim("tokenVersion", 1)
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );
        when(revocationService.isTokenRevoked(101L, 42L, 1)).thenReturn(true);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/audit-logs");
        req.addHeader("Authorization", "Bearer " + revokedToken);
        req.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");

        filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> {
            assertThat(TenantContextHolder.isPresent()).isFalse();
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        });

        verify(auditLogService).recordEvent(
                eq(101L),
                eq(42L),
                eq(null),
                eq("TOKEN_REVOKED"),
                eq("jwt_session"),
                eq("42"),
                eq(AuditOutcome.DENIED),
                eq("203.0.113.9"),
                anyMap());
    }

    @Test
    void allowsSystemAdminWithoutJwtCompanyIdToTargetSelectedCompanyViaHeader() throws Exception {
        BronxJwtAuthFilter filter = new BronxJwtAuthFilter(
                new JwtProperties(publicKeyBase64, "bronx-crm", 30));

        String systemAdminToken = signRsaToken(
                JWSAlgorithm.RS512,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("1:SYSTEM_ADMIN")
                        .claim("userType", "SYSTEM_ADMIN")
                        .claim("tokenUse", "access")
                        .claim("authorities", List.of("ROLE_SYSTEM_ADMIN"))
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );

        // Without X-Company-Id -> fail closed
        MockHttpServletRequest missingHeaderReq = new MockHttpServletRequest("GET", "/api/v1/documents");
        missingHeaderReq.addHeader("Authorization", "Bearer " + systemAdminToken);
        filter.doFilter(missingHeaderReq, new MockHttpServletResponse(), (r, s) -> {
            assertThat(TenantContextHolder.isPresent()).isFalse();
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        });

        // With positive X-Company-Id -> binds target tenant and retains admin capabilities
        MockHttpServletRequest targetedReq = new MockHttpServletRequest("GET", "/api/v1/documents");
        targetedReq.addHeader("Authorization", "Bearer " + systemAdminToken);
        targetedReq.addHeader("X-Company-Id", "202");
        AtomicReference<TenantContext> seen = new AtomicReference<>();
        filter.doFilter(targetedReq, new MockHttpServletResponse(), (r, s) -> seen.set(TenantContextHolder.get()));

        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().companyId()).isEqualTo(202L);
        assertThat(seen.get().userId()).isEqualTo(1L);
        assertThat(seen.get().isCompanyAdminOrHasPermission("DOCUMENT:MANAGE")).isTrue();
    }

    @Test
    void preventsTenantBoundUserFromSpoofingXCompanyIdHeader() throws Exception {
        BronxJwtAuthFilter filter = new BronxJwtAuthFilter(
                new JwtProperties(publicKeyBase64, "bronx-crm", 30));

        String userToken = signRsaToken(
                JWSAlgorithm.RS512,
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject("42:USER")
                        .claim("companyId", 101L)
                        .claim("tokenUse", "access")
                        .claim("authorities", List.of("ROLE_ADMIN"))
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );

        MockHttpServletRequest spoofReq = new MockHttpServletRequest("GET", "/api/v1/documents");
        spoofReq.addHeader("Authorization", "Bearer " + userToken);
        spoofReq.addHeader("X-Company-Id", "202");

        AtomicReference<TenantContext> seen = new AtomicReference<>();
        filter.doFilter(spoofReq, new MockHttpServletResponse(), (r, s) -> seen.set(TenantContextHolder.get()));

        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().companyId()).isEqualTo(101L);
    }

    private static String signRsaToken(JWSAlgorithm alg, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(alg), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) keyPair.getPrivate()));
        return jwt.serialize();
    }
}
