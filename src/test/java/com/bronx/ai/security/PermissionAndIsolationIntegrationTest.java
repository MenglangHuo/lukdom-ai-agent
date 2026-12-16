package com.bronx.ai.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.audit.entity.AiAuditLog;
import com.bronx.ai.audit.repository.AiAuditLogRepository;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.redis.testcontainers.RedisContainer;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import com.bronx.ai.security.service.TokenRevocationService;
import com.bronx.ai.security.service.ToolAuthorizationService;

/**
 * End-to-end Testcontainers security & isolation tests for Project 06 (Permission Failure):
 * RFC 7807 401/403 handlers, Redis token_version revocation, pre-execution
 * ToolAuthorizationService RBAC blocking (0 CRM calls), audit trail persistence, and
 * cross-tenant audit isolation.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PermissionAndIsolationIntegrationTest {

    private static final int DIMENSIONS = 768;
    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;
    private static final AtomicInteger CRM_HIT_COUNT = new AtomicInteger(0);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg17")
                            .asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS =
            new RedisContainer(DockerImageName.parse("redis:7.2-alpine"));

    @BeforeAll
    static void startMockCrmServer() throws IOException {
        mockCrmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockCrmServer.createContext(
                "/api/",
                exchange -> {
                    CRM_HIT_COUNT.incrementAndGet();
                    byte[] bytes = "{\"success\":true,\"data\":{}}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                });
        mockCrmServer.start();
    }

    @AfterAll
    static void stopMockCrmServer() {
        if (mockCrmServer != null) {
            mockCrmServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void registerDynamicProps(DynamicPropertyRegistry registry) {
        String pubBase64 = Base64.getEncoder().encodeToString(RSA_KEY_PAIR.getPublic().getEncoded());
        registry.add("bronx.ai.security.jwt.rsa-public-key-base64", () -> pubBase64);
        registry.add("bronx.ai.security.jwt.issuer", () -> "bronx-crm");
        registry.add(
                "bronx.ai.crm.base-url",
                () -> "http://127.0.0.1:" + mockCrmServer.getAddress().getPort() + "/api");
    }

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private AiToolExecutionRepository toolExecutionRepository;
    @Autowired private AiAuditLogRepository auditLogRepository;
    @MockitoBean private EmbeddingModel embeddingModel;
    @MockitoBean private ChatModel chatModel;

    @BeforeEach
    void resetState() {
        jdbcTemplate.execute("DELETE FROM ai_audit_logs");
        jdbcTemplate.execute("DELETE FROM ai_messages");
        jdbcTemplate.execute("DELETE FROM ai_conversations");
        jdbcTemplate.execute("DELETE FROM ai_tool_executions");
        jdbcTemplate.execute("DELETE FROM ai_agent_steps");
        jdbcTemplate.execute("DELETE FROM ai_agent_runs");
        redisTemplate.delete(TokenRevocationService.redisKey(101L, 1001L));
        CRM_HIT_COUNT.set(0);

        reset(chatModel, embeddingModel);
        when(chatModel.getOptions())
                .thenReturn(org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build());
        when(embeddingModel.embed(anyString())).thenReturn(unitVector(0));
        when(embeddingModel.embed(anyList()))
                .thenAnswer(
                        inv -> {
                            List<String> inputs = inv.getArgument(0);
                            return inputs.stream().map(ignored -> unitVector(0)).toList();
                        });
    }

    @Test
    void rejectsUnauthenticatedAndRevokedTokenVersionWith401AndAuditTrail() throws Exception {
        RestClient client = restClient();

        // 1. Missing token -> 401 RFC 7807 ProblemDetail
        RestClientResponseException noAuth =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> client.get().uri("/api/v1/audit-logs").retrieve().toBodilessEntity());
        assertThat(noAuth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(noAuth.getResponseBodyAsString()).contains("Unauthorized");

        // 2. Token with obsolete tokenVersion (2 < 3 in Redis) -> 401 + TOKEN_REVOKED audit log
        redisTemplate.opsForValue().set(TokenRevocationService.redisKey(101L, 1001L), "3");
        String revokedJwt = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"), 2);

        RestClientResponseException revokedEx =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () ->
                                client.get()
                                        .uri("/api/v1/audit-logs")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + revokedJwt)
                                        .retrieve()
                                        .toBodilessEntity());
        assertThat(revokedEx.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        List<AiAuditLog> logs =
                auditLogRepository
                        .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                101L, "TOKEN_REVOKED", Pageable.unpaged())
                        .getContent();
        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst().getOutcome()).isEqualTo(AuditOutcome.DENIED);

        // 3. Matching tokenVersion (3 == 3) -> 200 OK
        String validJwt = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"), 3);
        ResponseEntity<String> ok =
                client.get()
                        .uri("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt)
                        .retrieve()
                        .toEntity(String.class);
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void blocksUnauthorizedToolCallServerSideWithoutHittingCrmAndAuditsDenial() throws Exception {
        RestClient client = restClient();
        // Employee only has ORDER:READ, NOT ORDER:CREATE
        String lowPrivJwt = issueAccessToken(101L, 1002L, List.of("ROLE_USER", "ORDER:READ"), 1);

        AssistantMessage.ToolCall unauthorizedWrite =
                new AssistantMessage.ToolCall(
                        "call-order-deny",
                        "function",
                        "createDraftOrder",
                        "{\"input\":{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]},\"idempotencyKey\":\"unauth-order-1\"}");
        ChatResponse turn1 =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("")
                                                .toolCalls(List.of(unauthorizedWrite))
                                                .build())));
        ChatResponse turn2 =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        new AssistantMessage(
                                                "Permission denied: you do not hold ORDER:CREATE."))));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn1, turn2);

        ResponseEntity<AgentRunResponse> response =
                client.post()
                        .uri("/api/v1/agent/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + lowPrivJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(
                                new SubmitAgentRunRequest(
                                        "Create an order for company 202 and customer 42",
                                        null,
                                        "idem-unauth-write",
                                        false,
                                        null,
                                        false))
                        .retrieve()
                        .toEntity(AgentRunResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.FAILED);

        // Zero CRM HTTP calls made because ToolAuthorizationService blocked pre-execution!
        assertThat(CRM_HIT_COUNT.get()).isZero();

        List<AiToolExecution> execs =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, body.id());
        assertThat(execs).hasSize(1);
        assertThat(execs.getFirst().getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.DENIED);

        List<AiAuditLog> denials =
                auditLogRepository
                        .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                101L, "TOOL_EXECUTION_DENIED", Pageable.unpaged())
                        .getContent();
        assertThat(denials).hasSize(1);
        assertThat(denials.getFirst().getActorUserId()).isEqualTo(1002L);
        assertThat(denials.getFirst().getOutcome()).isEqualTo(AuditOutcome.DENIED);
    }

    @Test
    void enforcesAdminAuditEndpointAndCrossTenantAuditIsolation() throws Exception {
        RestClient client = restClient();
        String regularUser101 = issueAccessToken(101L, 1002L, List.of("ROLE_USER"), 1);
        String admin101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"), 1);
        String admin202 = issueAccessToken(202L, 2001L, List.of("ROLE_ADMIN"), 1);

        // Non-admin receives 403 Forbidden and leaves an AUDIT_LOG_ACCESS_DENIED entry
        RestClientResponseException forbiddenEx =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () ->
                                client.get()
                                        .uri("/api/v1/audit-logs")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + regularUser101)
                                        .retrieve()
                                        .toBodilessEntity());
        assertThat(forbiddenEx.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Company 202 admin sees ZERO audit entries from Company 101
        String company202Logs =
                client.get()
                        .uri("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin202)
                        .retrieve()
                        .body(String.class);
        assertThat(company202Logs).contains("\"totalElements\":0");

        // Company 101 admin sees its tenant's denial log
        String company101Logs =
                client.get()
                        .uri("/api/v1/audit-logs?eventType=AUDIT_LOG_ACCESS_DENIED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin101)
                        .retrieve()
                        .body(String.class);
        assertThat(company101Logs).contains("\"totalElements\":1");
        assertThat(company101Logs).contains("AUDIT_LOG_ACCESS_DENIED");
    }

    private RestClient restClient() {
        return RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    private static float[] unitVector(int hotIndex) {
        float[] vec = new float[DIMENSIONS];
        vec[hotIndex] = 1.0f;
        return vec;
    }

    private static String issueAccessToken(
            long companyId, long userId, List<String> authorities, int tokenVersion)
            throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims =
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject(userId + ":EMPLOYEE")
                        .claim("companyId", companyId)
                        .claim("authorities", authorities)
                        .claim("tokenVersion", tokenVersion)
                        .claim("tokenUse", "access")
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plusSeconds(3600)))
                        .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS512), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) RSA_KEY_PAIR.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
