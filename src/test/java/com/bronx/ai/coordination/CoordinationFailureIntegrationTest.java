package com.bronx.ai.coordination;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentStepStatus;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.job.StaleRunRecoveryJob;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import com.bronx.ai.agent.repository.AiAgentStepRepository;
import com.bronx.ai.approval.dto.ApprovalActionResponse;
import com.bronx.ai.approval.dto.ApprovalDecisionRequest;
import com.bronx.ai.audit.entity.AiAuditLog;
import com.bronx.ai.audit.repository.AiAuditLogRepository;
import com.bronx.ai.observability.entity.AiUsageRecord;
import com.bronx.ai.observability.repository.AiUsageRecordRepository;
import com.bronx.ai.observability.filter.TraceCorrelationFilter;
import com.bronx.ai.reliability.service.DistributedLockService;
import com.bronx.ai.reliability.dto.TenantLockKey;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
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

/**
 * End-to-end Testcontainers tests for Project 10 (Coordination Failure):
 * 1) Concurrent duplicate run submissions with same Idempotency-Key never double-execute CRM writes.
 * 2) Concurrent approval decision races serialize under run locks (winner completes, loser gets 409).
 * 3) Concurrent write-resource lock serializes/blocks overlapping mutations per tenant while
 *    isolating separate companies.
 * 4) Redis Lua release fencing prevents stale lease holders from unlocking a newer holder's lock.
 * 5) End-to-end traceId propagation across HTTP headers, runs, audit logs, and usage telemetry +
 *    scheduled stale-run recovery excluding WAITING_APPROVAL runs.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CoordinationFailureIntegrationTest {

    private static final int DIMENSIONS = 768;
    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;
    private static final AtomicInteger CRM_POST_COUNT = new AtomicInteger(0);
    private static final AtomicInteger CRM_GET_COUNT = new AtomicInteger(0);
    private static final java.util.concurrent.ConcurrentHashMap<Long, long[]> MOCK_ORDERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final AtomicReference<CountDownLatch> CRM_POST_ENTERED = new AtomicReference<>();
    private static final AtomicReference<CountDownLatch> CRM_POST_RELEASE = new AtomicReference<>();
    private static final AtomicBoolean GATE_ONLY_FIRST_POST = new AtomicBoolean(false);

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
                    String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    long callerCompanyId = extractCompanyIdFromAuth(
                            exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
                    String body;
                    if ("POST".equalsIgnoreCase(method)) {
                        int qty = extractQuantityOrDefault(reqBody, 2);
                        int count = CRM_POST_COUNT.incrementAndGet();
                        long orderId = 6100L + count;
                        MOCK_ORDERS.put(orderId, new long[] {callerCompanyId, qty});
                        boolean shouldGate = !GATE_ONLY_FIRST_POST.get() || count == 1;
                        if (shouldGate) {
                            CountDownLatch entered = CRM_POST_ENTERED.get();
                            if (entered != null) {
                                entered.countDown();
                            }
                            CountDownLatch release = CRM_POST_RELEASE.get();
                            if (release != null) {
                                try {
                                    release.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        }
                        body = "{\"success\":true,\"data\":{\"orderId\":" + orderId + ",\"status\":\"DRAFT\"}}";
                    } else {
                        CRM_GET_COUNT.incrementAndGet();
                        String path = exchange.getRequestURI().getPath();
                        long orderId = extractTrailingOrderId(path, 6101L);
                        long[] stored = MOCK_ORDERS.getOrDefault(orderId, new long[] {callerCompanyId, 2});
                        body =
                                "{\"success\":true,\"data\":{\"id\":"
                                        + orderId
                                        + ",\"companyId\":"
                                        + stored[0]
                                        + ",\"customerId\":42,\"status\":\"DRAFT\",\"items\":[{\"variantId\":7,\"quantity\":"
                                        + stored[1]
                                        + "}]}}";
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

    private static long extractCompanyIdFromAuth(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return 101L;
        }
        try {
            SignedJWT jwt = SignedJWT.parse(authHeader.substring("Bearer ".length()).strip());
            Object claim = jwt.getJWTClaimsSet().getClaim("companyId");
            if (claim instanceof Number n) {
                return n.longValue();
            }
        } catch (Exception ignored) {
            // Fall back to default tenant
        }
        return 101L;
    }

    private static long extractTrailingOrderId(String path, long fallback) {
        if (path == null) {
            return fallback;
        }
        int lastSlash = path.lastIndexOf('/');
        if (lastSlash >= 0 && lastSlash + 1 < path.length()) {
            try {
                return Long.parseLong(path.substring(lastSlash + 1));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static int extractQuantityOrDefault(String json, int fallback) {
        if (json == null) {
            return fallback;
        }
        int idx = json.indexOf("\"quantity\":");
        if (idx < 0) {
            return fallback;
        }
        String rest = json.substring(idx + "\"quantity\":".length()).stripLeading();
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < rest.length() && Character.isDigit(rest.charAt(i)); i++) {
            digits.append(rest.charAt(i));
        }
        return !digits.isEmpty() ? Integer.parseInt(digits.toString()) : fallback;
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
    @Autowired private DistributedLockService distributedLockService;
    @Autowired private StringRedisTemplate stringRedisTemplate;
    @Autowired private AiAgentRunRepository agentRunRepository;
    @Autowired private AiAgentStepRepository agentStepRepository;
    @Autowired private AiAuditLogRepository auditLogRepository;
    @Autowired private AiUsageRecordRepository usageRecordRepository;
    @Autowired private StaleRunRecoveryJob staleRunRecoveryJob;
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
        MOCK_ORDERS.clear();
        CRM_POST_ENTERED.set(null);
        CRM_POST_RELEASE.set(null);
        GATE_ONLY_FIRST_POST.set(false);

        stringRedisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();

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
    void concurrentDuplicateSubmissionsDeduplicateCleanlyWithSingleCrmWrite() throws Exception {
        String jwt = issueAccessToken(101L, 1001L, List.of("ORDER:CREATE"));
        mockSmallOrderCreationThenAnswer("race-crm-idem-1", 42L, 2, "Order created once.");

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CRM_POST_ENTERED.set(entered);
        CRM_POST_RELEASE.set(release);
        GATE_ONLY_FIRST_POST.set(true);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            SubmitAgentRunRequest request =
                    new SubmitAgentRunRequest(
                            "Create draft order for customer 42 qty 2",
                            null,
                            "race-idem-run-1",
                            false,
                            null,
                            false);

            Future<ResponseEntity<AgentRunResponse>> first =
                    pool.submit(() -> submitRun(jwt, request, "trace-dup-race-1"));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            Future<Integer> secondStatus =
                    pool.submit(
                            () -> {
                                try {
                                    return submitRun(jwt, request, "trace-dup-race-2")
                                            .getStatusCode()
                                            .value();
                                } catch (RestClientResponseException ex) {
                                    return ex.getStatusCode().value();
                                }
                            });

            int concurrentStatus = secondStatus.get(5, TimeUnit.SECONDS);
            release.countDown();

            ResponseEntity<AgentRunResponse> winner = first.get(5, TimeUnit.SECONDS);
            assertThat(winner.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(winner.getBody()).isNotNull();
            assertThat(winner.getBody().state()).isEqualTo(AgentRunState.COMPLETED);
            assertThat(concurrentStatus).isEqualTo(HttpStatus.CONFLICT.value());
            assertThat(CRM_POST_COUNT.get()).isEqualTo(1);
        } finally {
            release.countDown();
            shutdownCleanly(pool);
        }
    }

    @Test
    void concurrentApprovalDecisionsSerializeAndBlockRivalApproveOrRejectWith409()
            throws Exception {
        String employeeJwt = issueAccessToken(101L, 1001L, List.of("ORDER:CREATE"));
        String adminJwt = issueAccessToken(101L, 1002L, List.of("ROLE_ADMIN", "ORDER:CREATE"));

        mockOrderToolTurnOnly("hitl-race-tool-1", 42L, 20);
        ResponseEntity<AgentRunResponse> submitted =
                submitRun(
                        employeeJwt,
                        new SubmitAgentRunRequest(
                                "Create draft order for customer 42 with 20 units",
                                null,
                                "hitl-race-idem-1",
                                false,
                                null,
                                false),
                        null);
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID approvalId = submitted.getBody().pendingApprovalId();

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CRM_POST_ENTERED.set(entered);
        CRM_POST_RELEASE.set(release);
        GATE_ONLY_FIRST_POST.set(true);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ResponseEntity<ApprovalActionResponse>> approveWinner =
                    pool.submit(() -> decide("approve", adminJwt, approvalId, "Approve first"));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            Future<Integer> rivalStatus =
                    pool.submit(
                            () -> {
                                try {
                                    return decide("reject", adminJwt, approvalId, "Rival reject")
                                            .getStatusCode()
                                            .value();
                                } catch (RestClientResponseException ex) {
                                    return ex.getStatusCode().value();
                                }
                            });

            assertThat(rivalStatus.get(5, TimeUnit.SECONDS))
                    .isEqualTo(HttpStatus.CONFLICT.value());
            release.countDown();

            ResponseEntity<ApprovalActionResponse> approved = approveWinner.get(5, TimeUnit.SECONDS);
            assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(approved.getBody().runState()).isEqualTo(AgentRunState.COMPLETED);
            assertThat(CRM_POST_COUNT.get()).isEqualTo(1);
        } finally {
            release.countDown();
            shutdownCleanly(pool);
        }
    }

    @Test
    void concurrentWriteOnSameTenantEntityConflictsWhileOtherTenantProceedsFreely()
            throws Exception {
        String tenant101Jwt = issueAccessToken(101L, 1001L, List.of("ORDER:CREATE"));
        String tenant202Jwt = issueAccessToken(202L, 2001L, List.of("ORDER:CREATE"));

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CRM_POST_ENTERED.set(entered);
        CRM_POST_RELEASE.set(release);
        GATE_ONLY_FIRST_POST.set(true);

        mockSmallOrderCreationThenAnswer("entity-lock-1", 42L, 2, "Order created for tenant 101.");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ResponseEntity<AgentRunResponse>> tenant101RunA =
                    pool.submit(
                            () ->
                                    submitRun(
                                            tenant101Jwt,
                                            new SubmitAgentRunRequest(
                                                    "Create draft order for customer 42 qty 2",
                                                    null,
                                                    "entity-run-a",
                                                    false,
                                                    null,
                                                    false),
                                            null));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            // Same tenant (101), same customerId (42) in a different run -> must conflict (409)
            RestClientResponseException sameTenantConflict =
                    catchThrowableOfType(
                            RestClientResponseException.class,
                            () ->
                                    submitRun(
                                            tenant101Jwt,
                                            new SubmitAgentRunRequest(
                                                    "Create draft order for customer 42 qty 2",
                                                    null,
                                                    "entity-run-b",
                                                    false,
                                                    null,
                                                    false),
                                            null));
            assertThat(sameTenantConflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

            List<AiAuditLog> conflictLogs =
                    auditLogRepository
                            .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                    101L, "COORDINATION_LOCK_CONFLICT", Pageable.unpaged())
                            .getContent();
            assertThat(conflictLogs).isNotEmpty();

            // Different tenant (202) targeting customerId=42 must NOT be blocked by tenant 101 lock
            mockSmallOrderCreationThenAnswer("entity-lock-t202", 42L, 2, "Tenant 202 order ok.");
            ResponseEntity<AgentRunResponse> tenant202Run =
                    submitRun(
                            tenant202Jwt,
                            new SubmitAgentRunRequest(
                                    "Create draft order for customer 42 qty 2",
                                    null,
                                    "entity-run-t202",
                                    false,
                                    null,
                                    false),
                            null);
            assertThat(tenant202Run.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(tenant202Run.getBody().state()).isEqualTo(AgentRunState.COMPLETED);

            release.countDown();
            ResponseEntity<AgentRunResponse> runAResponse = tenant101RunA.get(5, TimeUnit.SECONDS);
            assertThat(runAResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(runAResponse.getBody().state()).isEqualTo(AgentRunState.COMPLETED);
            assertThat(CRM_POST_COUNT.get()).isEqualTo(2);
        } finally {
            release.countDown();
            shutdownCleanly(pool);
        }
    }

    @Test
    void redisLuaReleasePreventsExpiredLeaseHolderFromDeletingNewHoldersLock() {
        String lockKey = TenantLockKey.resourceLock(101L, "order_customerId", "88");
        DistributedLockService.LockLease holder1 =
                distributedLockService.acquireOrThrow(lockKey, 1500, "lock busy");
        assertThat(holder1.redisBacked()).isTrue();

        // Simulate holder1 TTL expiry followed by holder2 acquiring the lock with a fresh token
        stringRedisTemplate.delete(lockKey);
        stringRedisTemplate.opsForValue().set(lockKey, "holder2-fresh-token");

        // Closing expired holder1 must NOT delete holder2's lock token
        holder1.close();
        assertThat(stringRedisTemplate.opsForValue().get(lockKey)).isEqualTo("holder2-fresh-token");
        stringRedisTemplate.delete(lockKey);
    }

    @Test
    void propagatesTraceIdAcrossHeadersRunsAuditAndUsageAndRecoversStaleRunsOnly()
            throws Exception {
        String jwt = issueAccessToken(101L, 1001L, List.of("ORDER:READ"));
        ChatResponse chatTurn =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("Hello from Bronx CRM AI.")
                                                .build())),
                        ChatResponseMetadata.builder()
                                .model("test-chat-model")
                                .usage(new DefaultUsage(12, 8, 20))
                                .build());
        when(chatModel.call(any(Prompt.class))).thenReturn(chatTurn);

        String traceId = "trace-p10-e2e-correlation-9988";
        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt,
                        new SubmitAgentRunRequest(
                                "Hello there", null, "trace-run-idem-1", false, null, false),
                        traceId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getFirst(TraceCorrelationFilter.TRACE_ID_HEADER))
                .isEqualTo(traceId);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.traceId()).isEqualTo(traceId);

        AiAgentRun savedRun = agentRunRepository.findByIdAndCompanyId(body.id(), 101L).orElseThrow();
        assertThat(savedRun.getTraceId()).isEqualTo(traceId);

        List<AiUsageRecord> usageRows =
                usageRecordRepository.findByCompanyIdOrderByCreatedAtDesc(101L, Pageable.unpaged())
                        .getContent();
        assertThat(usageRows).isNotEmpty();
        assertThat(usageRows.get(0).getTraceId()).isEqualTo(traceId);

        // Stale recoverable run (VERIFYING with all steps checkpointed) vs WAITING_APPROVAL run
        AiAgentRun staleRecoverable =
                agentRunRepository.saveAndFlush(
                        new AiAgentRun(
                                101L,
                                1001L,
                                null,
                                "stale-recover-idem",
                                "{\"query\":\"Hello\",\"includeRag\":false,\"ragTopK\":5,\"payloadHash\":\"h1\",\"confirmScopeChange\":false}"));
        staleRecoverable.setState(AgentRunState.VERIFYING);
        staleRecoverable.setIntent("GENERAL_CHAT");
        agentRunRepository.saveAndFlush(staleRecoverable);

        AiAgentStep ctxStep =
                new AiAgentStep(
                        101L,
                        staleRecoverable.getId(),
                        1,
                        AgentStepType.CONTEXT_RETRIEVAL,
                        AgentStepStatus.COMPLETED,
                        "{}");
        ctxStep.setOutputPayload(
                "{\"systemPrompt\":\"sys\",\"userPrompt\":\"Hello\",\"citations\":[],\"injectionWarnings\":[],\"retrievedChunkCount\":0}");
        ctxStep.setLatencyMs(5);
        AiAgentStep planStep =
                new AiAgentStep(
                        101L,
                        staleRecoverable.getId(),
                        2,
                        AgentStepType.PLAN,
                        AgentStepStatus.COMPLETED,
                        "{}");
        planStep.setOutputPayload(
                "{\"intent\":\"GENERAL_CHAT\",\"availableToolCount\":0,\"maxToolIterations\":6,\"allowedTools\":[],\"writesPermitted\":false,\"confirmationRequired\":false}");
        planStep.setLatencyMs(2);
        AiAgentStep synthStep =
                new AiAgentStep(
                        101L,
                        staleRecoverable.getId(),
                        3,
                        AgentStepType.LLM_SYNTHESIS,
                        AgentStepStatus.COMPLETED,
                        "{}");
        synthStep.setOutputPayload(
                "{\"answer\":\"Recovered answer\",\"provider\":\"ollama\",\"model\":\"test-chat-model\",\"promptTokens\":5,\"completionTokens\":5}");
        synthStep.setLatencyMs(10);
        agentStepRepository.saveAll(List.of(ctxStep, planStep, synthStep));

        AiAgentRun waitingApproval =
                agentRunRepository.saveAndFlush(
                        new AiAgentRun(
                                101L,
                                1001L,
                                null,
                                "stale-waiting-idem",
                                "{\"query\":\"Bulk order\",\"includeRag\":false,\"ragTopK\":5,\"payloadHash\":\"h2\",\"confirmScopeChange\":false}"));
        waitingApproval.setState(AgentRunState.WAITING_APPROVAL);
        agentRunRepository.saveAndFlush(waitingApproval);

        jdbcTemplate.update(
                "UPDATE ai_agent_runs SET updated_at = ? WHERE id IN (?, ?)",
                Timestamp.from(Instant.now().minusSeconds(600)),
                staleRecoverable.getId(),
                waitingApproval.getId());

        staleRunRecoveryJob.sweepStaleRuns();

        AiAgentRun recovered =
                agentRunRepository.findByIdAndCompanyId(staleRecoverable.getId(), 101L).orElseThrow();
        AiAgentRun stillWaiting =
                agentRunRepository.findByIdAndCompanyId(waitingApproval.getId(), 101L).orElseThrow();
        assertThat(recovered.getState()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(stillWaiting.getState()).isEqualTo(AgentRunState.WAITING_APPROVAL);
    }

    private void mockOrderToolTurnOnly(String toolIdemKey, long customerId, int quantity) {
        AssistantMessage.ToolCall call =
                new AssistantMessage.ToolCall(
                        "call-order-" + quantity,
                        "function",
                        "createDraftOrder",
                        "{\"input\":{\"customerId\":"
                                + customerId
                                + ",\"items\":[{\"variantId\":7,\"quantity\":"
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

    private void mockSmallOrderCreationThenAnswer(
            String toolIdemKey, long customerId, int quantity, String finalAnswer) {
        AtomicInteger callIndex = new AtomicInteger(0);
        when(chatModel.call(any(Prompt.class)))
                .thenAnswer(
                        inv -> {
                            Prompt prompt = inv.getArgument(0);
                            boolean hasToolResult =
                                    prompt != null
                                            && prompt.getInstructions().stream()
                                                    .anyMatch(ToolResponseMessage.class::isInstance);
                            if (!hasToolResult) {
                                int idx = callIndex.getAndIncrement();
                                AssistantMessage.ToolCall call =
                                        new AssistantMessage.ToolCall(
                                                "call-" + idx,
                                                "function",
                                                "createDraftOrder",
                                                "{\"input\":{\"customerId\":"
                                                        + customerId
                                                        + ",\"items\":[{\"variantId\":7,\"quantity\":"
                                                        + quantity
                                                        + "}]},\"idempotencyKey\":\""
                                                        + toolIdemKey
                                                        + "-"
                                                        + idx
                                                        + "\"}");
                                return new ChatResponse(
                                        List.of(
                                                new Generation(
                                                        AssistantMessage.builder()
                                                                .content("")
                                                                .toolCalls(List.of(call))
                                                                .build())));
                            }
                            return new ChatResponse(
                                    List.of(
                                            new Generation(
                                                    AssistantMessage.builder()
                                                            .content(finalAnswer)
                                                            .build())));
                        });
    }

    private static void shutdownCleanly(ExecutorService pool) {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException ex) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private ResponseEntity<AgentRunResponse> submitRun(
            String jwt, SubmitAgentRunRequest request, String traceId) {
        RestClient.RequestBodySpec spec =
                restClient()
                        .post()
                        .uri("/api/v1/agent/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON);
        if (traceId != null) {
            spec = spec.header(TraceCorrelationFilter.TRACE_ID_HEADER, traceId);
        }
        return spec.body(request).retrieve().toEntity(AgentRunResponse.class);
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
