package com.bronx.ai.agent.service.planner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.agent.service.context.AgentRunContext;
import com.bronx.ai.agent.service.context.AgentRunContextHolder;
import com.bronx.ai.audit.entity.AiAuditLog;
import com.bronx.ai.audit.repository.AiAuditLogRepository;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.reliability.context.ScopeContextHolder;
import com.bronx.ai.reliability.dto.ScopePolicyContext;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import com.bronx.ai.tools.service.ToolExecutionService;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end Testcontainers tests for Project 08 (Scope Drift):
 * 1) Analytical/reporting prompts hide mutating tools from {@link ToolCallingChatOptions}.
 * 2) Defense-in-depth runtime {@link com.bronx.ai.reliability.service.ScopePolicyGuard} blocks
 *    out-of-scope write tool execution, records {@code DENIED} + {@code SCOPE_DRIFT_BLOCKED}, and
 *    makes zero CRM HTTP calls.
 * 3) Mixed read+write prompts require {@code confirmScopeChange=true} before mutating CRM state.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ScopeDriftIntegrationTest {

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
                "/api/v1/orders",
                exchange -> {
                    CRM_HIT_COUNT.incrementAndGet();
                    String method = exchange.getRequestMethod();
                    String body;
                    if ("POST".equalsIgnoreCase(method)) {
                        body = "{\"success\":true,\"data\":{\"orderId\":5001,\"status\":\"DRAFT\"}}";
                    } else {
                        body =
                                "{\"success\":true,\"data\":{\"id\":5001,\"companyId\":101,\"customerId\":42,"
                                        + "\"status\":\"DRAFT\",\"items\":[{\"variantId\":7,\"quantity\":2}]}}";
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
    @Autowired private ToolExecutionService toolExecutionService;
    @Autowired private JsonMapper jsonMapper;
    @MockitoBean private EmbeddingModel embeddingModel;
    @MockitoBean private ChatModel chatModel;

    @BeforeEach
    void resetState() {
        jdbcTemplate.execute("DELETE FROM ai_usage_records");
        jdbcTemplate.execute("DELETE FROM ai_audit_logs");
        jdbcTemplate.execute("DELETE FROM ai_messages");
        jdbcTemplate.execute("DELETE FROM ai_conversations");
        jdbcTemplate.execute("DELETE FROM ai_tool_executions");
        jdbcTemplate.execute("DELETE FROM ai_agent_steps");
        jdbcTemplate.execute("DELETE FROM ai_agent_runs");
        CRM_HIT_COUNT.set(0);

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

    @AfterEach
    void cleanupThreadLocals() {
        ScopeContextHolder.clear();
        AgentRunContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    void analyticalPromptHidesWriteToolsFromChatClientToolCallingOptions() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "Q3 overdue invoices total $12,400 across 3 accounts.")))));

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Summarize overdue invoices for Q3 and suggest what we should do",
                                null,
                                "idem-scope-analytics",
                                false,
                                null,
                                false));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(body.intent()).isEqualTo("ANALYTICS_REPORTING");
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.NOT_REQUIRED);
        assertThat(CRM_HIT_COUNT.get()).isZero();

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        ToolCallingChatOptions options =
                (ToolCallingChatOptions) promptCaptor.getValue().getOptions();
        assertThat(options).isNotNull();
        assertThat(options.getToolCallbacks())
                .extracting(cb -> cb.getToolDefinition().name())
                .contains("getCustomerById", "searchInvoices")
                .doesNotContain("createDraftOrder");
    }

    @Test
    void runtimeScopePolicyGuardBlocksOutOfScopeWriteEvenWithAdminJwt() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));

        // Create a valid persisted analytical run to anchor FK for ai_tool_executions
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(new Generation(new AssistantMessage("Analytical summary.")))));
        ResponseEntity<AgentRunResponse> runRes =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Summarize Q3 revenue report",
                                null,
                                "idem-scope-guard-exec",
                                false,
                                null,
                                false));
        UUID runId = runRes.getBody().id();

        TenantContext tenant =
                new TenantContext(
                        101L,
                        1001L,
                        jwt101,
                        Set.of("ROLE_ADMIN", "ORDER:CREATE"),
                        1,
                        "127.0.0.1");
        TenantContextHolder.set(tenant);
        AgentRunContextHolder.set(new AgentRunContext(runId, 101L, 1001L, List.of(), jsonMapper));
        ScopeContextHolder.set(
                new ScopePolicyContext(
                        runId, 101L, "ANALYTICS_REPORTING", Set.of("searchInvoices")));

        ToolDescriptor writeDesc =
                new ToolDescriptor(
                        "createDraftOrder",
                        "order",
                        "Create draft order",
                        ToolRiskLevel.HIGH_RISK_WRITE,
                        Set.of("ORDER:CREATE"),
                        true);

        ToolResult<?> blocked =
                toolExecutionService.execute(
                        writeDesc,
                        new OrderPayload(42L),
                        "tool-idem-scope-1",
                        () -> {
                            CRM_HIT_COUNT.incrementAndGet();
                            return "{\"orderId\":999}";
                        });

        assertThat(blocked).isInstanceOf(ToolResult.Error.class);
        ToolResult.Error err = (ToolResult.Error) blocked;
        assertThat(err.code()).isEqualTo("SCOPE_DRIFT_BLOCKED");
        assertThat(err.message()).contains("Scope drift blocked");
        assertThat(CRM_HIT_COUNT.get()).isZero();

        List<AiToolExecution> executions =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, runId);
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.DENIED);

        List<AiAuditLog> logs =
                auditLogRepository
                        .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                101L, "SCOPE_DRIFT_BLOCKED", Pageable.unpaged())
                        .getContent();
        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst().getOutcome()).isEqualTo(AuditOutcome.DENIED);
    }

    @Test
    void mixedReadAndWritePromptRequiresConfirmationBeforeMutatingCrm() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));
        String mixedQuery = "Summarize overdue invoices and create draft order for customer 42";

        // Step 1: Unconfirmed -> pauses at planner confirmation gate without touching LLM or CRM
        ResponseEntity<AgentRunResponse> paused =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                mixedQuery, null, "idem-scope-pause-1", false, null, false, false));

        assertThat(paused.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse pausedBody = paused.getBody();
        assertThat(pausedBody).isNotNull();
        assertThat(pausedBody.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(pausedBody.intent()).isEqualTo("ANALYTICS_REPORTING");
        assertThat(pausedBody.verificationStatus()).isEqualTo(AgentVerificationStatus.NOT_REQUIRED);
        assertThat(pausedBody.answer()).contains("confirmScopeChange=true");
        assertThat(pausedBody.toolExecutionIds()).isEmpty();
        assertThat(CRM_HIT_COUNT.get()).isZero();
        verify(chatModel, never()).call(any(Prompt.class));

        List<AiAuditLog> escalations =
                auditLogRepository
                        .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                101L, "SCOPE_ESCALATION_CONFIRMATION_REQUIRED", Pageable.unpaged())
                        .getContent();
        assertThat(escalations).hasSize(1);
        assertThat(escalations.getFirst().getOutcome()).isEqualTo(AuditOutcome.ESCALATED);

        // Step 2: Explicit confirmScopeChange=true -> allows createDraftOrder and completes VERIFIED
        AssistantMessage.ToolCall createCall =
                new AssistantMessage.ToolCall(
                        "call-order-1",
                        "function",
                        "createDraftOrder",
                        "{\"input\":{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]},\"idempotencyKey\":\"crm-order-idem-2\"}");
        ChatResponse turn1 =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("")
                                                .toolCalls(List.of(createCall))
                                                .build())));
        ChatResponse turn2 =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        new AssistantMessage(
                                                "Draft order #5001 created for customer 42."))));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn1, turn2);

        ResponseEntity<AgentRunResponse> confirmed =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                mixedQuery, null, "idem-scope-confirm-2", false, null, false, true));

        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse confirmedBody = confirmed.getBody();
        assertThat(confirmedBody).isNotNull();
        assertThat(confirmedBody.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(confirmedBody.intent()).isEqualTo("ORDER_MUTATION");
        assertThat(confirmedBody.verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(confirmedBody.toolExecutionIds()).hasSize(1);
        // 1 POST + 1 read-after-write GET verification lookup
        assertThat(CRM_HIT_COUNT.get()).isEqualTo(2);
    }

    private record OrderPayload(long customerId) {}

    private ResponseEntity<AgentRunResponse> submitRun(String jwt, SubmitAgentRunRequest request) {
        return RestClient.create("http://localhost:" + port)
                .post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toEntity(AgentRunResponse.class);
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
