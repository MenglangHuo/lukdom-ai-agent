package com.bronx.ai.reliability.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.audit.entity.AiAuditLog;
import com.bronx.ai.audit.repository.AiAuditLogRepository;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.observability.entity.AiUsageRecord;
import com.bronx.ai.observability.repository.AiUsageRecordRepository;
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
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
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
import com.bronx.ai.reliability.service.ExecutionLoopGuard;

/**
 * End-to-end Testcontainers tests for Project 07 (Looping):
 * duplicate tool-call cycle termination, max iteration budget enforcement,
 * token budget exhaustion, ai_usage_records persistence, and tenant-scoped /api/v1/usage.
 */
@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "bronx.ai.agent.max-tool-iterations=3",
            "bronx.ai.guard.max-tool-calls-per-run=5",
            "bronx.ai.guard.max-duplicate-calls=2",
            "bronx.ai.guard.max-token-budget-per-run=500",
            "bronx.ai.guard.max-run-duration-seconds=15"
        })
@ActiveProfiles("test")
class LoopGuardIntegrationTest {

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
                    byte[] bytes =
                            "{\"success\":true,\"data\":{\"id\":42,\"name\":\"Acme Corp\"}}"
                                    .getBytes(StandardCharsets.UTF_8);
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
    @Autowired private AiUsageRecordRepository usageRecordRepository;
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
    void stopsDuplicateToolLoopSafelyWithCancelledExecutionAndAuditLog() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));

        AssistantMessage.ToolCall repeatedLookup =
                new AssistantMessage.ToolCall(
                        "call-dup", "function", "getCustomerById", "{\"customerId\":42}");
        ChatResponse loopTurn =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("")
                                                .toolCalls(List.of(repeatedLookup))
                                                .build())));
        // Every turn asks for the exact same customer lookup forever
        when(chatModel.call(any(Prompt.class))).thenReturn(loopTurn);

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Look up customer 42", null, "idem-dup-loop", false, null, true));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(body.errorMessage()).contains("duplicate tool-call loop");

        // Only 2 CRM calls allowed before 3rd identical signature trips ExecutionLoopGuard
        assertThat(CRM_HIT_COUNT.get()).isEqualTo(2);

        List<AiToolExecution> execs =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, body.id());
        assertThat(execs).hasSize(3);
        assertThat(execs.getLast().getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.CANCELLED);

        List<AiAuditLog> loopAudits =
                auditLogRepository
                        .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                101L, "LOOP_GUARD_TRIGGERED", Pageable.unpaged())
                        .getContent();
        assertThat(loopAudits).hasSize(1);
        assertThat(loopAudits.getFirst().getOutcome()).isEqualTo(AuditOutcome.FAILED);

        Integer savedMessages =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ai_messages", Integer.class);
        assertThat(savedMessages).isZero();
    }

    @Test
    void stopsWhenTokenBudgetExceededAndIsolatesUsageEndpointByTenant() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));
        String jwt202 = issueAccessToken(202L, 2001L, List.of("ROLE_ADMIN"));

        ChatResponseMetadata metadata =
                ChatResponseMetadata.builder()
                        .model("gpt-oss:120b-cloud")
                        .usage(new DefaultUsage(350, 200, 550))
                        .build();
        ChatResponse priceyTurn =
                new ChatResponse(
                        List.of(new Generation(new AssistantMessage("Expensive reply"))), metadata);
        when(chatModel.call(any(Prompt.class))).thenReturn(priceyTurn);

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Summarize all records", null, "idem-token-cap", false, null, false));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(body.errorMessage()).contains("exceeded budget of 500");

        List<AiUsageRecord> records =
                usageRecordRepository
                        .findByCompanyIdOrderByCreatedAtDesc(101L, Pageable.unpaged())
                        .getContent();
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().getTotalTokens()).isEqualTo(550);

        String usage101 =
                restClient()
                        .get()
                        .uri("/api/v1/usage")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt101)
                        .retrieve()
                        .body(String.class);
        assertThat(usage101).contains("\"totalElements\":1");
        assertThat(usage101).contains("\"totalTokens\":550");

        String usage202 =
                restClient()
                        .get()
                        .uri("/api/v1/usage")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt202)
                        .retrieve()
                        .body(String.class);
        assertThat(usage202).contains("\"totalElements\":0");
    }

    @Test
    void stopsRunWhenMaxIterationsExceededAcrossDistinctToolCalls() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));

        ChatResponse t1 = toolTurn("c1", 101L);
        ChatResponse t2 = toolTurn("c2", 102L);
        ChatResponse t3 = toolTurn("c3", 103L);
        ChatResponse t4 = toolTurn("c4", 104L);
        when(chatModel.call(any(Prompt.class))).thenReturn(t1, t2, t3, t4);

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Walk all customers", null, "idem-max-iter", false, null, false));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(body.errorMessage()).contains("exceeded maximum reasoning iterations (3)");
        assertThat(CRM_HIT_COUNT.get()).isEqualTo(3);
    }

    private static ChatResponse toolTurn(String callId, long customerId) {
        AssistantMessage.ToolCall call =
                new AssistantMessage.ToolCall(
                        callId,
                        "function",
                        "getCustomerById",
                        "{\"customerId\":" + customerId + "}");
        return new ChatResponse(
                List.of(
                        new Generation(
                                AssistantMessage.builder()
                                        .content("")
                                        .toolCalls(List.of(call))
                                        .build())));
    }

    private ResponseEntity<AgentRunResponse> submitRun(
            String jwt, SubmitAgentRunRequest request) {
        return restClient()
                .post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toEntity(AgentRunResponse.class);
    }

    private RestClient restClient() {
        return RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    private static float[] unitVector(int hotIndex) {
        float[] vec = new float[DIMENSIONS];
        vec[hotIndex] = 1.0f;
        return vec;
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
