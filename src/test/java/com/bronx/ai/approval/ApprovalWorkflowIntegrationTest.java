package com.bronx.ai.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.bronx.ai.approval.dto.ApprovalActionResponse;
import com.bronx.ai.approval.dto.ApprovalDecisionRequest;
import com.bronx.ai.approval.enums.ApprovalStatus;
import com.bronx.ai.approval.job.ApprovalExpirationJob;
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
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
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
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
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

/**
 * End-to-end Testcontainers tests for Project 09 (Bad Escalation):
 * 1) High-risk bulk order pauses cleanly in WAITING_APPROVAL (HTTP 202 Accepted) with 0 CRM hits.
 * 2) Separation of duties blocks self-approval (service 403 + DB CHECK constraint), blocks
 *    unauthorized employees (403), and isolates tenants (404).
 * 3) Independent Company Admin / APPROVAL:DECIDE approval resumes deterministically, executes CRM
 *    once + read-after-write GET verification (COMPLETED / VERIFIED), and prevents duplicate approve (409).
 * 4) Reject, requester cancel, and ApprovalExpirationJob close runs cleanly as FAILED with 0 CRM hits.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApprovalWorkflowIntegrationTest {

    private static final int DIMENSIONS = 768;
    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;
    private static final AtomicInteger CRM_POST_COUNT = new AtomicInteger(0);
    private static final AtomicInteger CRM_GET_COUNT = new AtomicInteger(0);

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
                "/api/v1/orders",
                exchange -> {
                    String method = exchange.getRequestMethod();
                    String body;
                    if ("POST".equalsIgnoreCase(method)) {
                        CRM_POST_COUNT.incrementAndGet();
                        body = "{\"success\":true,\"data\":{\"orderId\":5001,\"status\":\"DRAFT\"}}";
                    } else {
                        CRM_GET_COUNT.incrementAndGet();
                        body =
                                "{\"success\":true,\"data\":{\"id\":5001,\"companyId\":101,\"customerId\":42,"
                                        + "\"status\":\"DRAFT\",\"items\":[{\"variantId\":7,\"quantity\":25}]}}";
                    }
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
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
    @Autowired private AiToolExecutionRepository toolExecutionRepository;
    @Autowired private AiAuditLogRepository auditLogRepository;
    @Autowired private ApprovalExpirationJob approvalExpirationJob;
    @MockitoBean private EmbeddingModel embeddingModel;
    @MockitoBean private ChatModel chatModel;

    @BeforeEach
    void resetState() {
        jdbcTemplate.execute("DELETE FROM ai_approvals");
        jdbcTemplate.execute("DELETE FROM ai_usage_records");
        jdbcTemplate.execute("DELETE FROM ai_audit_logs");
        jdbcTemplate.execute("DELETE FROM ai_messages");
        jdbcTemplate.execute("DELETE FROM ai_conversations");
        jdbcTemplate.execute("DELETE FROM ai_tool_executions");
        jdbcTemplate.execute("DELETE FROM ai_agent_steps");
        jdbcTemplate.execute("DELETE FROM ai_agent_runs");
        CRM_POST_COUNT.set(0);
        CRM_GET_COUNT.set(0);

        reset(chatModel, embeddingModel);
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(embeddingModel.embed(anyString())).thenReturn(unitVector(0));
        when(embeddingModel.embed(anyList()))
                .thenAnswer(
                        inv -> {
                            List<String> inputs = inv.getArgument(0);
                            return inputs.stream().map(ignored -> unitVector(0)).toList();
                        });
    }

    @Test
    void pausesBulkOrderForApprovalEnforcesSeparationOfDutiesAndCompletesVerifiedOnApprove()
            throws Exception {
        String employee1001Jwt = issueAccessToken(101L, 1001L, List.of("ORDER:CREATE"));
        String reviewer1003LowPrivJwt = issueAccessToken(101L, 1003L, List.of("ORDER:READ"));
        String admin1002Jwt = issueAccessToken(101L, 1002L, List.of("ROLE_ADMIN", "ORDER:CREATE"));
        String otherTenantAdminJwt = issueAccessToken(202L, 2001L, List.of("ROLE_ADMIN"));

        mockBulkOrderToolCall("crm-bulk-idem-1", 25);

        // 1. Employee submits high-quantity order -> pauses cleanly at WAITING_APPROVAL (202 Accepted)
        ResponseEntity<AgentRunResponse> submitted =
                submitRun(
                        employee1001Jwt,
                        new SubmitAgentRunRequest(
                                "Create draft order for customer 42 with 25 units",
                                null,
                                "idem-hitl-approve-1",
                                false,
                                null,
                                false));

        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        AgentRunResponse waitingBody = submitted.getBody();
        assertThat(waitingBody).isNotNull();
        assertThat(waitingBody.state()).isEqualTo(AgentRunState.WAITING_APPROVAL);
        assertThat(waitingBody.verificationStatus()).isEqualTo(AgentVerificationStatus.PENDING);
        assertThat(waitingBody.pendingApprovalId()).isNotNull();
        UUID approvalId = waitingBody.pendingApprovalId();
        UUID runId = waitingBody.id();

        // Zero CRM HTTP requests sent while pending human approval
        assertThat(CRM_POST_COUNT.get()).isZero();
        assertThat(CRM_GET_COUNT.get()).isZero();

        // Resuming a WAITING_APPROVAL run manually via /resume must reject with 409 Conflict
        RestClientResponseException resumeBlocked =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () ->
                                restClient()
                                        .post()
                                        .uri("/api/v1/agent/runs/" + runId + "/resume")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1002Jwt)
                                        .retrieve()
                                        .toBodilessEntity());
        assertThat(resumeBlocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 2a. Separation of duties: original requester CANNOT approve their own action (403)
        RestClientResponseException selfApprove =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> decide("approve", employee1001Jwt, approvalId, "Self attempt"));
        assertThat(selfApprove.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 2b. Non-approver employee lacking APPROVAL:DECIDE / Admin gets 403
        RestClientResponseException unauthorizedApprove =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> decide("approve", reviewer1003LowPrivJwt, approvalId, "Unauthorized"));
        assertThat(unauthorizedApprove.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 2c. Cross-tenant admin gets 404
        RestClientResponseException crossTenantApprove =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> decide("approve", otherTenantAdminJwt, approvalId, "Cross tenant"));
        assertThat(crossTenantApprove.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 2d. PostgreSQL V4 constraint prevents self-decision even if bypassed at SQL level
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE ai_approvals SET status = 'APPROVED', decided_by = requested_by, "
                                                + "decided_at = now() WHERE id = ?",
                                        approvalId))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Still 0 CRM hits after all rejected attempts
        assertThat(CRM_POST_COUNT.get()).isZero();

        // 3. Independent Company A Admin views queue and approves -> executes once + verifies via GET
        String queueJson =
                restClient()
                        .get()
                        .uri("/api/v1/approvals?status=PENDING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1002Jwt)
                        .retrieve()
                        .body(String.class);
        assertThat(queueJson).contains(approvalId.toString());

        ResponseEntity<ApprovalActionResponse> approved =
                decide("approve", admin1002Jwt, approvalId, "Verified bulk order request");

        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        ApprovalActionResponse actionBody = approved.getBody();
        assertThat(actionBody).isNotNull();
        assertThat(actionBody.approval().status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(actionBody.approval().decidedBy()).isEqualTo(1002L);
        assertThat(actionBody.runState()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(actionBody.verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);

        // Exactly 1 POST write + 1 read-after-write GET verification!
        assertThat(CRM_POST_COUNT.get()).isEqualTo(1);
        assertThat(CRM_GET_COUNT.get()).isEqualTo(1);

        List<AiToolExecution> execs =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, runId);
        assertThat(execs).hasSize(1);
        assertThat(execs.getFirst().getVerificationStatus())
                .isEqualTo(AiToolExecution.VerificationStatus.VERIFIED);

        List<AiAuditLog> approvedAudits =
                auditLogRepository
                        .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                101L, "APPROVAL_APPROVED", Pageable.unpaged())
                        .getContent();
        assertThat(approvedAudits).hasSize(1);
        assertThat(approvedAudits.getFirst().getOutcome()).isEqualTo(AuditOutcome.SUCCESS);

        // 4. Duplicate /approve on non-PENDING row is rejected with 409 Conflict (no duplicate CRM call)
        RestClientResponseException duplicateApprove =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> decide("approve", admin1002Jwt, approvalId, "Replay"));
        assertThat(duplicateApprove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(CRM_POST_COUNT.get()).isEqualTo(1);
    }

    @Test
    void handlesRejectionRequesterCancellationAndScheduledExpirationCleanly() throws Exception {
        String employee1001Jwt = issueAccessToken(101L, 1001L, List.of("ORDER:CREATE"));
        String admin1002Jwt = issueAccessToken(101L, 1002L, List.of("ROLE_ADMIN"));

        // Case A: Reject by Admin
        mockBulkOrderToolCall("crm-bulk-reject-1", 20);
        AgentRunResponse r1 =
                submitRun(
                                employee1001Jwt,
                                new SubmitAgentRunRequest(
                                        "Create draft order for 20 units", null, "idem-hitl-reject", false, null, false))
                        .getBody();
        ApprovalActionResponse rejected =
                decide("reject", admin1002Jwt, r1.pendingApprovalId(), "Budget frozen").getBody();
        assertThat(rejected.approval().status()).isEqualTo(ApprovalStatus.REJECTED);
        assertThat(rejected.runState()).isEqualTo(AgentRunState.FAILED);
        assertThat(rejected.errorMessage()).contains("Budget frozen");

        // Case B: Cancel by Original Requester
        mockBulkOrderToolCall("crm-bulk-cancel-1", 30);
        AgentRunResponse r2 =
                submitRun(
                                employee1001Jwt,
                                new SubmitAgentRunRequest(
                                        "Create draft order for 30 units", null, "idem-hitl-cancel", false, null, false))
                        .getBody();
        ApprovalActionResponse cancelled =
                decide("cancel", employee1001Jwt, r2.pendingApprovalId(), "No longer needed").getBody();
        assertThat(cancelled.approval().status()).isEqualTo(ApprovalStatus.CANCELLED);
        assertThat(cancelled.runState()).isEqualTo(AgentRunState.FAILED);

        // Case C: Scheduled Expiration Sweeper closes overdue PENDING approvals cleanly
        mockBulkOrderToolCall("crm-bulk-expire-1", 40);
        AgentRunResponse r3 =
                submitRun(
                                employee1001Jwt,
                                new SubmitAgentRunRequest(
                                        "Create draft order for 40 units", null, "idem-hitl-expire", false, null, false))
                        .getBody();
        UUID expiringId = r3.pendingApprovalId();
        jdbcTemplate.update(
                "UPDATE ai_approvals SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(30)),
                expiringId);

        approvalExpirationJob.sweepExpiredApprovals();

        String expiredJson =
                restClient()
                        .get()
                        .uri("/api/v1/approvals/" + expiringId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1002Jwt)
                        .retrieve()
                        .body(String.class);
        assertThat(expiredJson).contains("\"status\":\"EXPIRED\"");

        RestClientResponseException lateApprove =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> decide("approve", admin1002Jwt, expiringId, "Too late"));
        assertThat(lateApprove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Zero CRM POST/GET calls executed across reject, cancel, and expired cases
        assertThat(CRM_POST_COUNT.get()).isZero();
        assertThat(CRM_GET_COUNT.get()).isZero();
    }

    private void mockBulkOrderToolCall(String toolIdemKey, int quantity) {
        AssistantMessage.ToolCall call =
                new AssistantMessage.ToolCall(
                        "call-bulk-" + quantity,
                        "function",
                        "createDraftOrder",
                        "{\"input\":{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":"
                                + quantity
                                + "}]},\"idempotencyKey\":\""
                                + toolIdemKey
                                + "\"}");
        ChatResponse turn =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("")
                                                .toolCalls(List.of(call))
                                                .build())));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn);
    }

    private ResponseEntity<AgentRunResponse> submitRun(String jwt, SubmitAgentRunRequest request) {
        return restClient()
                .post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toEntity(AgentRunResponse.class);
    }

    private ResponseEntity<ApprovalActionResponse> decide(
            String action, String jwt, UUID approvalId, String reason) {
        return restClient()
                .post()
                .uri("/api/v1/approvals/" + approvalId + "/" + action)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ApprovalDecisionRequest(reason))
                .retrieve()
                .toEntity(ApprovalActionResponse.class);
    }

    private RestClient restClient() {
        return RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    private static float[] unitVector(int index) {
        float[] vec = new float[DIMENSIONS];
        vec[index] = 1.0f;
        return vec;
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

    private static String issueAccessToken(long companyId, long userId, List<String> authorities)
            throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims =
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject(userId + ":EMPLOYEE")
                        .claim("companyId", companyId)
                        .claim("authorities", authorities)
                        .claim("tokenUse", "access")
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plusSeconds(3600)))
                        .build();
        SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        signed.sign(new RSASSASigner((RSAPrivateKey) RSA_KEY_PAIR.getPrivate()));
        return signed.serialize();
    }
}
