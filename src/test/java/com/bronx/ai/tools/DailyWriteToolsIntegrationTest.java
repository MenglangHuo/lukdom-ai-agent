package com.bronx.ai.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.EntityReferenceDto;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.approval.dto.ApprovalActionResponse;
import com.bronx.ai.approval.dto.ApprovalDecisionRequest;
import com.bronx.ai.approval.enums.ApprovalStatus;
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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
 * End-to-end integration tests for daily CRM write tools ({@code updateOrderStatus},
 * {@code createInvoiceFromOrder}, {@code voidInvoice}, {@code createPayment}) and their paired
 * read-after-write verifiers, HITL escalation gates, separation of duties, and dashboard
 * {@code entityReferences}.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class DailyWriteToolsIntegrationTest {

    private static final int DIMENSIONS = 768;
    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;

    private static final AtomicInteger ORDER_PATCH_COUNT = new AtomicInteger(0);
    private static final AtomicInteger ORDER_GET_COUNT = new AtomicInteger(0);
    private static final AtomicInteger INVOICE_POST_COUNT = new AtomicInteger(0);
    private static final AtomicInteger INVOICE_GET_COUNT = new AtomicInteger(0);
    private static final AtomicInteger PAYMENT_POST_COUNT = new AtomicInteger(0);
    private static final AtomicInteger PAYMENT_GET_COUNT = new AtomicInteger(0);

    private static final AtomicReference<String> LAST_ORDER_IDEMPOTENCY = new AtomicReference<>();
    private static final AtomicReference<String> LAST_INVOICE_IDEMPOTENCY = new AtomicReference<>();
    private static final AtomicReference<String> LAST_PAYMENT_IDEMPOTENCY = new AtomicReference<>();

    private static final AtomicReference<String> CRM_ORDER_STATUS = new AtomicReference<>("POSTED");
    private static final AtomicReference<String> CRM_INVOICE_STATUS = new AtomicReference<>("UNPAID");
    private static final AtomicReference<String> CRM_PAYMENT_AMOUNT = new AtomicReference<>("250.00");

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
                "/api/v1/orders/",
                exchange -> {
                    String method = exchange.getRequestMethod();
                    if ("PATCH".equalsIgnoreCase(method)) {
                        ORDER_PATCH_COUNT.incrementAndGet();
                        LAST_ORDER_IDEMPOTENCY.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                        String reqBody =
                                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                        String status = reqBody.contains("VOID") ? "VOID" : "POSTED";
                        CRM_ORDER_STATUS.set(status);
                        respondJson(
                                exchange,
                                200,
                                "{\"success\":true,\"data\":{\"id\":5001,\"orderNumber\":\"ORD-5001\","
                                        + "\"companyId\":101,\"status\":\""
                                        + status
                                        + "\"}}");
                    } else {
                        ORDER_GET_COUNT.incrementAndGet();
                        respondJson(
                                exchange,
                                200,
                                "{\"success\":true,\"data\":{\"id\":5001,\"orderNumber\":\"ORD-5001\","
                                        + "\"companyId\":101,\"status\":\""
                                        + CRM_ORDER_STATUS.get()
                                        + "\",\"deleted\":false}}");
                    }
                });

        mockCrmServer.createContext(
                "/api/v1/invoices",
                exchange -> {
                    String method = exchange.getRequestMethod();
                    String path = exchange.getRequestURI().getPath();
                    if ("POST".equalsIgnoreCase(method) && path.endsWith("/from-order")) {
                        INVOICE_POST_COUNT.incrementAndGet();
                        LAST_INVOICE_IDEMPOTENCY.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                        respondJson(
                                exchange,
                                201,
                                "{\"success\":true,\"data\":{\"id\":88,\"invoiceNumber\":\"INV-88\","
                                        + "\"company\":{\"id\":101},\"order\":{\"id\":5001},"
                                        + "\"totalAmount\":250.00,\"status\":\""
                                        + CRM_INVOICE_STATUS.get()
                                        + "\"}}");
                    } else if ("POST".equalsIgnoreCase(method) && path.endsWith("/void")) {
                        INVOICE_POST_COUNT.incrementAndGet();
                        LAST_INVOICE_IDEMPOTENCY.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                        respondJson(
                                exchange,
                                200,
                                "{\"success\":true,\"data\":{\"id\":88,\"invoiceNumber\":\"INV-88\","
                                        + "\"company\":{\"id\":101},\"status\":\"VOID\"}}");
                    } else {
                        INVOICE_GET_COUNT.incrementAndGet();
                        respondJson(
                                exchange,
                                200,
                                "{\"success\":true,\"data\":{\"id\":88,\"invoiceNumber\":\"INV-88\","
                                        + "\"company\":{\"id\":101},\"order\":{\"id\":5001},"
                                        + "\"totalAmount\":250.00,\"status\":\""
                                        + CRM_INVOICE_STATUS.get()
                                        + "\",\"deleted\":false}}");
                    }
                });

        mockCrmServer.createContext(
                "/api/v1/payments",
                exchange -> {
                    String method = exchange.getRequestMethod();
                    if ("POST".equalsIgnoreCase(method)) {
                        PAYMENT_POST_COUNT.incrementAndGet();
                        LAST_PAYMENT_IDEMPOTENCY.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                        respondJson(
                                exchange,
                                201,
                                "{\"success\":true,\"data\":{\"id\":701,\"paymentNumber\":\"PAY-701\","
                                        + "\"company\":{\"id\":101},\"invoice\":{\"id\":88},"
                                        + "\"amount\":250.00,\"status\":\"COMPLETED\",\"paymentMethod\":\"BANK_TRANSFER\"}}");
                    } else {
                        PAYMENT_GET_COUNT.incrementAndGet();
                        respondJson(
                                exchange,
                                200,
                                "{\"success\":true,\"data\":{\"id\":701,\"paymentNumber\":\"PAY-701\","
                                        + "\"company\":{\"id\":101},\"invoice\":{\"id\":88},"
                                        + "\"amount\":"
                                        + CRM_PAYMENT_AMOUNT.get()
                                        + ",\"status\":\"COMPLETED\",\"paymentMethod\":\"BANK_TRANSFER\"}}");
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

        ORDER_PATCH_COUNT.set(0);
        ORDER_GET_COUNT.set(0);
        INVOICE_POST_COUNT.set(0);
        INVOICE_GET_COUNT.set(0);
        PAYMENT_POST_COUNT.set(0);
        PAYMENT_GET_COUNT.set(0);
        LAST_ORDER_IDEMPOTENCY.set(null);
        LAST_INVOICE_IDEMPOTENCY.set(null);
        LAST_PAYMENT_IDEMPOTENCY.set(null);
        CRM_ORDER_STATUS.set("POSTED");
        CRM_INVOICE_STATUS.set("UNPAID");
        CRM_PAYMENT_AMOUNT.set("250.00");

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
    void updatesOrderStatusDirectlyWithPatchAndReadAfterWriteVerification() throws Exception {
        String staffJwt = issueAccessToken(101L, 1001L, List.of("ORDER:UPDATE", "ORDER:READ"));
        mockToolThenAnswer(
                "updateOrderStatus",
                "{\"input\":{\"orderId\":5001,\"status\":\"POSTED\"},\"idempotencyKey\":\"idem-ord-post-1\"}",
                "Order 5001 status updated to POSTED.");

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        staffJwt,
                        new SubmitAgentRunRequest(
                                "Approve order 5001 and mark posted",
                                null,
                                "run-ord-post-1",
                                false,
                                null,
                                false));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(body.entityReferences())
                .extracting(EntityReferenceDto::dashboardPath)
                .contains("/orders/5001");
        assertThat(ORDER_PATCH_COUNT.get()).isEqualTo(1);
        assertThat(ORDER_GET_COUNT.get()).isEqualTo(1);
        assertThat(LAST_ORDER_IDEMPOTENCY.get()).isEqualTo("idem-ord-post-1");
    }

    @Test
    void escalatesCreateInvoiceFromOrderThroughHitlEnforcesSeparationAndCompletesVerified()
            throws Exception {
        String staffJwt = issueAccessToken(101L, 1001L, List.of("INVOICE:CREATE", "INVOICE:READ"));
        String adminJwt = issueAccessToken(101L, 1002L, List.of("ROLE_ADMIN", "INVOICE:CREATE", "INVOICE:READ"));

        mockSingleToolCall(
                "createInvoiceFromOrder",
                "{\"input\":{\"orderId\":5001,\"orderNumber\":\"ORD-5001\"},\"idempotencyKey\":\"idem-inv-create-1\"}");

        ResponseEntity<AgentRunResponse> submitted =
                submitRun(
                        staffJwt,
                        new SubmitAgentRunRequest(
                                "Create invoice from order 5001",
                                null,
                                "run-inv-create-1",
                                false,
                                null,
                                false));

        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        AgentRunResponse waiting = submitted.getBody();
        assertThat(waiting).isNotNull();
        assertThat(waiting.state()).isEqualTo(AgentRunState.WAITING_APPROVAL);
        assertThat(waiting.pendingApprovalId()).isNotNull();
        assertThat(INVOICE_POST_COUNT.get()).isZero();

        UUID approvalId = waiting.pendingApprovalId();
        UUID runId = waiting.id();

        RestClientResponseException selfApprove =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () -> decide("approve", staffJwt, approvalId, "Self approval"));
        assertThat(selfApprove.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(INVOICE_POST_COUNT.get()).isZero();

        ResponseEntity<ApprovalActionResponse> approved =
                decide("approve", adminJwt, approvalId, "Finance approved");

        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        ApprovalActionResponse action = approved.getBody();
        assertThat(action).isNotNull();
        assertThat(action.approval().status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(action.runState()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(action.verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(INVOICE_POST_COUNT.get()).isEqualTo(1);
        assertThat(INVOICE_GET_COUNT.get()).isEqualTo(1);
        assertThat(LAST_INVOICE_IDEMPOTENCY.get()).isEqualTo("idem-inv-create-1");

        AgentRunResponse completed = fetchRun(staffJwt, runId);
        assertThat(completed.entityReferences())
                .anySatisfy(
                        ref -> {
                            assertThat(ref.entityType()).isEqualTo("invoice");
                            assertThat(ref.dashboardPath()).isEqualTo("/invoices/88");
                            assertThat(ref.label()).isEqualTo("INV-88");
                        });
    }

    @Test
    void escalatesCreatePaymentAndVoidOrderAndFailsClosedWhenVerificationFails()
            throws Exception {
        String staffJwt =
                issueAccessToken(
                        101L,
                        1001L,
                        List.of("PAYMENT:CREATE", "PAYMENT:READ", "ORDER:UPDATE", "INVOICE:UPDATE"));
        String adminJwt =
                issueAccessToken(
                        101L,
                        1002L,
                        List.of(
                                "ROLE_ADMIN",
                                "PAYMENT:CREATE",
                                "PAYMENT:READ",
                                "ORDER:UPDATE",
                                "INVOICE:UPDATE"));

        // 1. createPayment -> HITL -> admin approve -> verified + /payments/701 reference
        mockSingleToolCall(
                "createPayment",
                "{\"input\":{\"invoiceId\":88,\"amount\":250.00,\"paymentMethod\":\"BANK_TRANSFER\"},"
                        + "\"idempotencyKey\":\"idem-pay-create-1\"}");
        ResponseEntity<AgentRunResponse> payWaiting =
                submitRun(
                        staffJwt,
                        new SubmitAgentRunRequest(
                                "Record payment for invoice 88",
                                null,
                                "run-pay-1",
                                false,
                                null,
                                false));
        assertThat(payWaiting.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(PAYMENT_POST_COUNT.get()).isZero();

        ResponseEntity<ApprovalActionResponse> payApproved =
                decide("approve", adminJwt, payWaiting.getBody().pendingApprovalId(), "Verified transfer");
        assertThat(payApproved.getBody().runState()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(payApproved.getBody().verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(PAYMENT_POST_COUNT.get()).isEqualTo(1);
        assertThat(PAYMENT_GET_COUNT.get()).isEqualTo(1);
        assertThat(LAST_PAYMENT_IDEMPOTENCY.get()).isEqualTo("idem-pay-create-1");

        AgentRunResponse payCompleted = fetchRun(staffJwt, payWaiting.getBody().id());
        assertThat(payCompleted.entityReferences())
                .anySatisfy(
                        ref -> {
                            assertThat(ref.entityType()).isEqualTo("payment");
                            assertThat(ref.dashboardPath()).isEqualTo("/payments/701");
                            assertThat(ref.label()).isEqualTo("PAY-701");
                        });

        // 2. updateOrderStatus with VOID keyword escalates cleanly to HITL before PATCH
        mockSingleToolCall(
                "updateOrderStatus",
                "{\"input\":{\"orderId\":5001,\"status\":\"VOID\",\"reason\":\"Customer cancelled\"},"
                        + "\"idempotencyKey\":\"idem-ord-void-1\"}");
        ResponseEntity<AgentRunResponse> voidOrderWaiting =
                submitRun(
                        staffJwt,
                        new SubmitAgentRunRequest(
                                "Void order 5001", null, "run-ord-void-1", false, null, false));
        assertThat(voidOrderWaiting.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(ORDER_PATCH_COUNT.get()).isZero();

        ResponseEntity<ApprovalActionResponse> voidOrderApproved =
                decide(
                        "approve",
                        adminJwt,
                        voidOrderWaiting.getBody().pendingApprovalId(),
                        "Approved order void");
        assertThat(voidOrderApproved.getBody().runState()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(voidOrderApproved.getBody().verificationStatus())
                .isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(ORDER_PATCH_COUNT.get()).isEqualTo(1);
        assertThat(ORDER_GET_COUNT.get()).isEqualTo(1);

        // 3. voidInvoice fails closed if CRM GET shows invoice remained UNPAID
        CRM_INVOICE_STATUS.set("UNPAID");
        mockSingleToolCall(
                "voidInvoice",
                "{\"input\":{\"invoiceId\":88,\"reason\":\"Duplicate\"},\"idempotencyKey\":\"idem-inv-void-1\"}");
        ResponseEntity<AgentRunResponse> voidInvWaiting =
                submitRun(
                        staffJwt,
                        new SubmitAgentRunRequest(
                                "Void invoice 88", null, "run-inv-void-1", false, null, false));
        assertThat(voidInvWaiting.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        ResponseEntity<ApprovalActionResponse> voidInvFailed =
                decide(
                        "approve",
                        adminJwt,
                        voidInvWaiting.getBody().pendingApprovalId(),
                        "Approved invoice void");
        assertThat(voidInvFailed.getBody().runState()).isEqualTo(AgentRunState.FAILED);
        assertThat(voidInvFailed.getBody().verificationStatus())
                .isEqualTo(AgentVerificationStatus.FAILED);

        List<AiToolExecution> voidExecs =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(
                        101L, voidInvWaiting.getBody().id());
        assertThat(voidExecs).hasSize(1);
        assertThat(voidExecs.getFirst().getVerificationStatus())
                .isEqualTo(AiToolExecution.VerificationStatus.FAILED);
    }

    private void mockSingleToolCall(String toolName, String argsJson) {
        AssistantMessage.ToolCall call =
                new AssistantMessage.ToolCall("call-" + toolName, "function", toolName, argsJson);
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

    private void mockToolThenAnswer(String toolName, String argsJson, String finalAnswer) {
        AssistantMessage.ToolCall call =
                new AssistantMessage.ToolCall("call-" + toolName, "function", toolName, argsJson);
        ChatResponse turn1 =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("")
                                                .toolCalls(List.of(call))
                                                .build())));
        ChatResponse turn2 =
                new ChatResponse(
                        List.of(new Generation(AssistantMessage.builder().content(finalAnswer).build())));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn1, turn2);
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

    private AgentRunResponse fetchRun(String jwt, UUID runId) {
        return restClient()
                .get()
                .uri("/api/v1/agent/runs/" + runId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .retrieve()
                .body(AgentRunResponse.class);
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

    private static void respondJson(
            com.sun.net.httpserver.HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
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
