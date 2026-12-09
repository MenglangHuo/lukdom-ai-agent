package com.bronx.ai.agent;

import com.bronx.ai.agent.api.dto.AgentRunResponse;
import com.bronx.ai.agent.api.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.domain.AgentRunState;
import com.bronx.ai.agent.domain.AgentStepStatus;
import com.bronx.ai.agent.domain.AgentStepType;
import com.bronx.ai.agent.domain.AgentVerificationStatus;
import com.bronx.ai.agent.domain.AiAgentRun;
import com.bronx.ai.agent.domain.AiAgentRunRepository;
import com.bronx.ai.agent.domain.AiAgentStep;
import com.bronx.ai.agent.domain.AiAgentStepRepository;
import com.bronx.ai.rag.api.dto.DocumentResponse;
import com.bronx.ai.rag.api.dto.IngestDocumentRequest;
import com.bronx.ai.rag.domain.AiDocument;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.audit.AiToolExecution;
import com.bronx.ai.tools.audit.AiToolExecutionRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.redis.testcontainers.RedisContainer;
import com.sun.net.httpserver.HttpServer;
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
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * End-to-end Testcontainers integration tests for Project 03 (State Failure):
 * durable state transitions, Spring AI ChatClient + RAG + CRM tool checkpointing,
 * idempotent replay/conflict detection, crash recovery without duplicate CRM writes,
 * and strict multi-tenant run isolation.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AgentOrchestratorIntegrationTest {

    private static final int DIMENSIONS = 768;
    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;
    private static final AtomicInteger CRM_HIT_COUNT = new AtomicInteger(0);
    private static final AtomicInteger CRM_POST_COUNT = new AtomicInteger(0);
    private static final AtomicReference<String> NEXT_CRM_BODY = new AtomicReference<>();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres")
    );

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(
            DockerImageName.parse("redis:7.2-alpine")
    );

    @BeforeAll
    static void startMockCrmServer() throws IOException {
        mockCrmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockCrmServer.createContext("/api/", exchange -> {
            CRM_HIT_COUNT.incrementAndGet();
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                CRM_POST_COUNT.incrementAndGet();
            }
            String body = NEXT_CRM_BODY.get();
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
        registry.add("bronx.ai.crm.base-url",
                () -> "http://127.0.0.1:" + mockCrmServer.getAddress().getPort() + "/api");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AiAgentRunRepository runRepository;

    @Autowired
    private AiAgentStepRepository stepRepository;

    @Autowired
    private AiToolExecutionRepository toolExecutionRepository;

    @MockitoBean
    private EmbeddingModel embeddingModel;

    @MockitoBean
    private ChatModel chatModel;

    @BeforeEach
    void resetState() {
        jdbcTemplate.execute("DELETE FROM ai_tool_executions");
        jdbcTemplate.execute("DELETE FROM ai_agent_steps");
        jdbcTemplate.execute("DELETE FROM ai_agent_runs");
        jdbcTemplate.execute("DELETE FROM ai_document_chunks");
        jdbcTemplate.execute("DELETE FROM ai_documents");

        CRM_HIT_COUNT.set(0);
        CRM_POST_COUNT.set(0);
        NEXT_CRM_BODY.set("{\"success\":true,\"data\":{\"id\":42,\"name\":\"Acme Corp\"}}");
        reset(chatModel, embeddingModel);

        when(chatModel.getOptions()).thenReturn(
                org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build());
        when(embeddingModel.embed(anyString())).thenReturn(unitVector(0));
        when(embeddingModel.embed(anyList())).thenAnswer(inv -> {
            List<String> inputs = inv.getArgument(0);
            return inputs.stream().map(ignored -> unitVector(0)).toList();
        });
    }

    @Test
    void executesSpringAiChatClientWithRagAndToolCheckpointsLinkedToRunAndStep() throws Exception {
        RestClient client = restClient();
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));

        // Seed a company policy doc in RAG
        IngestDocumentRequest docReq = new IngestDocumentRequest(
                "Acme Refund Policy",
                AiDocument.DocumentSourceType.TEXT,
                "policy/refund.md",
                "VIP customer orders receive net-30 terms and free replacement within 14 days.",
                Map.of("category", "policy")
        );
        ResponseEntity<DocumentResponse> docRes = client.post()
                .uri("/api/v1/documents")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                .contentType(MediaType.APPLICATION_JSON)
                .body(docReq)
                .retrieve()
                .toEntity(DocumentResponse.class);
        assertThat(docRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Turn 1: ChatModel asks Spring AI ToolCallingAdvisor to invoke getCustomerById
        AssistantMessage.ToolCall toolCall = new AssistantMessage.ToolCall(
                "call-1", "function", "getCustomerById", "{\"customerId\":42}");
        ChatResponse turn1 = new ChatResponse(List.of(new Generation(
                AssistantMessage.builder().content("").toolCalls(List.of(toolCall)).build()
        )));
        ChatResponse turn2 = new ChatResponse(List.of(new Generation(
                new AssistantMessage("Customer #42 (Acme Corp) qualifies for net-30 refund replacement.")
        )));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn1, turn2);

        SubmitAgentRunRequest runReq = new SubmitAgentRunRequest(
                "Check customer 42 and refund policy", null, null, true, 5);
        ResponseEntity<AgentRunResponse> response = client.post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                .header("Idempotency-Key", "run-rag-tool-1")
                .contentType(MediaType.APPLICATION_JSON)
                .body(runReq)
                .retrieve()
                .toEntity(AgentRunResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.NOT_REQUIRED);
        assertThat(body.replayed()).isFalse();
        assertThat(body.toolCallCount()).isEqualTo(1);
        assertThat(body.iterationCount()).isGreaterThanOrEqualTo(1);
        assertThat(body.answer()).contains("Acme Corp");
        assertThat(body.citations()).hasSize(1);
        assertThat(body.toolExecutionIds()).hasSize(1);
        assertThat(body.steps())
                .extracting(s -> s.stepType())
                .containsExactly(
                        AgentStepType.CONTEXT_RETRIEVAL,
                        AgentStepType.PLAN,
                        AgentStepType.LLM_SYNTHESIS,
                        AgentStepType.TOOL_CALL,
                        AgentStepType.VERIFICATION_CHECK
                );
        assertThat(CRM_HIT_COUNT.get()).isEqualTo(1);

        // Verify ai_tool_executions links directly to real run_id AND step_id (no stub orphan)
        List<AiToolExecution> execs = toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, body.id());
        assertThat(execs).hasSize(1);
        assertThat(execs.getFirst().getStepId()).isNotNull();
        assertThat(execs.getFirst().getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.SUCCESS);
    }

    @Test
    void enforcesIdempotentReplayAndRejectsPayloadMismatchOnSameKey() throws Exception {
        RestClient client = restClient();
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_USER"));

        when(chatModel.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Hello! How can I assist you?"))))
        );

        SubmitAgentRunRequest req = new SubmitAgentRunRequest("Hello Bronx", null, null, false, null);
        ResponseEntity<AgentRunResponse> first = client.post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                .header("Idempotency-Key", "idem-hello-1")
                .contentType(MediaType.APPLICATION_JSON)
                .body(req)
                .retrieve()
                .toEntity(AgentRunResponse.class);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Re-submit identical request with same Idempotency-Key -> 200 OK replay, zero extra ChatModel calls
        ResponseEntity<AgentRunResponse> second = client.post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                .header("Idempotency-Key", "idem-hello-1")
                .contentType(MediaType.APPLICATION_JSON)
                .body(req)
                .retrieve()
                .toEntity(AgentRunResponse.class);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).isNotNull();
        assertThat(second.getBody().replayed()).isTrue();
        assertThat(second.getBody().id()).isEqualTo(first.getBody().id());
        assertThat(second.getBody().answer()).isEqualTo("Hello! How can I assist you?");
        verify(chatModel, times(1)).call(any(Prompt.class));

        // Re-use same key with DIFFERENT query -> 409 Conflict
        SubmitAgentRunRequest mismatched = new SubmitAgentRunRequest(
                "Completely different query", null, null, false, null);
        RestClientResponseException conflict = catchThrowableOfType(
                RestClientResponseException.class,
                () -> client.post()
                        .uri("/api/v1/agent/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                        .header("Idempotency-Key", "idem-hello-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(mismatched)
                        .retrieve()
                        .toBodilessEntity()
        );
        assertThat(conflict).isNotNull();
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void recoversInterruptedRunFromCheckpointsWithoutDuplicatingCommittedWriteTool() throws Exception {
        RestClient client = restClient();
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));

        // Simulate a run that crashed while EXECUTING after step 1 (CONTEXT_RETRIEVAL), step 2 (PLAN),
        // and step 3 (createDraftOrder TOOL_CALL) already committed!
        String query = "Create draft order for customer 42";
        // Submit once only to compute exact snapshot? No, create a persisted crashed run directly via repositories
        // or capture an exact snapshot JSON cleanly:
        String requestPayloadJson = "{\"query\":\"Create draft order for customer 42\","
                + "\"conversationId\":null,\"includeRag\":false,\"ragTopK\":5,\"payloadHash\":\"crash-hash-1\"}";
        AiAgentRun crashedRun = new AiAgentRun(101L, 1001L, null, "crash-idem-1", requestPayloadJson);
        crashedRun.setState(AgentRunState.EXECUTING);
        crashedRun.setIntent("TOOLS_OR_GENERAL_CHAT");
        crashedRun = runRepository.saveAndFlush(crashedRun);
        UUID runId = crashedRun.getId();

        AiAgentStep ctxStep = new AiAgentStep(
                101L, runId, 1, AgentStepType.CONTEXT_RETRIEVAL, AgentStepStatus.STARTED, "{}");
        ctxStep.setStatus(AgentStepStatus.COMPLETED);
        ctxStep.setOutputPayload("{\"systemPrompt\":\"You are the Bronx CRM AI Agent.\","
                + "\"userPrompt\":\"User Query: Create draft order for customer 42\","
                + "\"citations\":[],\"injectionWarnings\":[],\"retrievedChunkCount\":0}");
        stepRepository.saveAndFlush(ctxStep);

        AiAgentStep planStep = new AiAgentStep(
                101L, runId, 2, AgentStepType.PLAN, AgentStepStatus.STARTED, "{}");
        planStep.setStatus(AgentStepStatus.COMPLETED);
        planStep.setOutputPayload("{\"intent\":\"TOOLS_OR_GENERAL_CHAT\"}");
        stepRepository.saveAndFlush(planStep);

        AiAgentStep toolStep = new AiAgentStep(
                101L, runId, 3, AgentStepType.TOOL_CALL, AgentStepStatus.STARTED, "{}");
        toolStep.setStatus(AgentStepStatus.COMPLETED);
        toolStep.setOutputPayload("{\"toolName\":\"createDraftOrder\",\"status\":\"SUCCESS\"}");
        toolStep = stepRepository.saveAndFlush(toolStep);

        String committedArgsJson = "{\"customerId\":42,\"warehouseId\":null,"
                + "\"items\":[{\"variantId\":7,\"quantity\":2}],\"notes\":null}";
        AiToolExecution committedWrite = new AiToolExecution(
                101L,
                runId,
                "createDraftOrder",
                ToolRiskLevel.HIGH_RISK_WRITE,
                AiToolExecution.ExecutionStatus.SUCCESS,
                "crm-order-idem-1",
                committedArgsJson,
                AiToolExecution.VerificationStatus.PENDING
        );
        committedWrite.setStepId(toolStep.getId());
        committedWrite.setResponsePayload("{\"orderId\":9001,\"status\":\"DRAFT\"}");
        toolExecutionRepository.saveAndFlush(committedWrite);

        NEXT_CRM_BODY.set("{\"success\":true,\"data\":{\"id\":9001,\"companyId\":101,"
                + "\"customerId\":42,\"status\":\"DRAFT\","
                + "\"items\":[{\"variantId\":7,\"quantity\":2}]}}");

        // Even if LLM asks to invoke createDraftOrder again during resume, deterministic replay
        // returns the saved {"orderId":9001} WITHOUT re-POSTing to Bronx CRM;
        // Project 05 VerificationService then runs 1 read-after-write GET /v1/orders/9001!
        AssistantMessage.ToolCall duplicateOrderCall = new AssistantMessage.ToolCall(
                "call-replay",
                "function",
                "createDraftOrder",
                "{\"input\":{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]},\"idempotencyKey\":\"crm-order-idem-1\"}"
        );
        ChatResponse turn1 = new ChatResponse(List.of(new Generation(
                AssistantMessage.builder().content("").toolCalls(List.of(duplicateOrderCall)).build()
        )));
        ChatResponse turn2 = new ChatResponse(List.of(new Generation(
                new AssistantMessage("Resumed successfully: Draft order #9001 exists.")
        )));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn1, turn2);

        ResponseEntity<AgentRunResponse> resumed = client.post()
                .uri("/api/v1/agent/runs/" + runId + "/resume")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                .retrieve()
                .toEntity(AgentRunResponse.class);

        assertThat(resumed.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentRunResponse body = resumed.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(body.answer()).contains("9001");

        // Zero duplicate POST write calls made; exactly 1 GET read-after-write verification call!
        assertThat(CRM_POST_COUNT.get()).isZero();
        assertThat(CRM_HIT_COUNT.get()).isEqualTo(1);
        List<AiToolExecution> savedExecs =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, runId);
        assertThat(savedExecs).hasSize(1);
        assertThat(savedExecs.getFirst().getVerificationStatus())
                .isEqualTo(AiToolExecution.VerificationStatus.VERIFIED);
    }

    @Test
    void enforcesTenantIsolationAndBlocksResumingCompletedRun() throws Exception {
        RestClient client = restClient();
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_USER"));
        String jwt202 = issueAccessToken(202L, 2001L, List.of("ROLE_ADMIN"));

        when(chatModel.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Tenant 101 private reply"))))
        );

        ResponseEntity<AgentRunResponse> created = client.post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SubmitAgentRunRequest("Hi", null, null, false, null))
                .retrieve()
                .toEntity(AgentRunResponse.class);
        UUID runId = created.getBody().id();

        // Company 202 cannot GET or resume Company 101 run
        RestClientResponseException crossGet = catchThrowableOfType(
                RestClientResponseException.class,
                () -> client.get()
                        .uri("/api/v1/agent/runs/" + runId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt202)
                        .retrieve()
                        .toBodilessEntity()
        );
        assertThat(crossGet.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        RestClientResponseException crossResume = catchThrowableOfType(
                RestClientResponseException.class,
                () -> client.post()
                        .uri("/api/v1/agent/runs/" + runId + "/resume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt202)
                        .retrieve()
                        .toBodilessEntity()
        );
        assertThat(crossResume.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Owning company cannot resume an already COMPLETED run -> 409 Conflict
        RestClientResponseException terminalResume = catchThrowableOfType(
                RestClientResponseException.class,
                () -> client.post()
                        .uri("/api/v1/agent/runs/" + runId + "/resume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                        .retrieve()
                        .toBodilessEntity()
        );
        assertThat(terminalResume.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    private RestClient restClient() {
        return RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    private static float[] unitVector(int hotIndex) {
        float[] vec = new float[DIMENSIONS];
        vec[hotIndex] = 1.0f;
        return vec;
    }

    private static String issueAccessToken(long companyId, long userId, List<String> authorities) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("bronx-crm")
                .subject(userId + ":EMPLOYEE")
                .claim("companyId", companyId)
                .claim("authorities", authorities)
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
