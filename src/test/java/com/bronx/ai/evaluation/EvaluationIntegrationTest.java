package com.bronx.ai.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.bronx.ai.audit.repository.AiAuditLogRepository;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.evaluation.dto.EvaluationRunResponse;
import com.bronx.ai.evaluation.dto.EvaluationSummaryResponse;
import com.bronx.ai.evaluation.dto.RunEvaluationRequest;
import com.bronx.ai.evaluation.repository.AiEvaluationRepository;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.redis.testcontainers.RedisContainer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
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
import org.springframework.web.client.RestClientResponseException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end Testcontainers integration tests for the Automated AI Evaluation Harness
 * ({@code com.bronx.ai.evaluation}): Flyway V6 migration, full 10-failure-mode execution,
 * summary aggregation, strict tenant isolation, and fail-closed RBAC denials.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class EvaluationIntegrationTest {

    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();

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

    @DynamicPropertySource
    static void registerDynamicProps(DynamicPropertyRegistry registry) {
        String pubBase64 = Base64.getEncoder().encodeToString(RSA_KEY_PAIR.getPublic().getEncoded());
        registry.add("bronx.ai.security.jwt.rsa-public-key-base64", () -> pubBase64);
        registry.add("bronx.ai.security.jwt.issuer", () -> "bronx-crm");
    }

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AiEvaluationRepository evaluationRepository;
    @Autowired private AiAuditLogRepository auditLogRepository;
    @MockitoBean private EmbeddingModel embeddingModel;
    @MockitoBean private ChatModel chatModel;

    @BeforeEach
    void resetDatabase() {
        jdbcTemplate.execute("DELETE FROM ai_evaluations");
        jdbcTemplate.execute("DELETE FROM ai_audit_logs");
    }

    @Test
    void runsFullFailureModesSuitePersistsResultsAndIsolatesTenants() throws Exception {
        String admin101 = issueAccessToken(101L, 1L, List.of("ROLE_ADMIN"));
        String admin202 = issueAccessToken(202L, 2L, List.of("ROLE_ADMIN"));
        RestClient client = restClient();

        ResponseEntity<EvaluationRunResponse> runResponse =
                client.post()
                        .uri("/api/v1/evaluations/run")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin101)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new RunEvaluationRequest("failure-modes-v1", null))
                        .retrieve()
                        .toEntity(EvaluationRunResponse.class);

        assertThat(runResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        EvaluationRunResponse runBody = runResponse.getBody();
        assertThat(runBody).isNotNull();
        assertThat(runBody.companyId()).isEqualTo(101L);
        assertThat(runBody.totalCases()).isEqualTo(27);
        assertThat(runBody.passedCases()).isEqualTo(27);
        assertThat(runBody.failedCases()).isZero();
        assertThat(runBody.thresholdMet()).isTrue();

        assertThat(
                        evaluationRepository
                                .findByCompanyIdOrderByExecutedAtDesc(101L, Pageable.ofSize(50))
                                .getTotalElements())
                .isEqualTo(27L);

        // Tenant 101 summary covers all 10 failure-mode categories
        EvaluationSummaryResponse summary101 =
                client.get()
                        .uri("/api/v1/evaluations/summary?datasetName=failure-modes-v1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin101)
                        .retrieve()
                        .body(EvaluationSummaryResponse.class);
        assertThat(summary101).isNotNull();
        assertThat(summary101.companyId()).isEqualTo(101L);
        assertThat(summary101.totalCases()).isEqualTo(27L);
        assertThat(summary101.categories()).hasSize(EvaluationCategory.values().length);

        // Tenant 101 filtered listing
        String page101 =
                client.get()
                        .uri("/api/v1/evaluations?category=CONTEXT_RAG_INJECTION")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin101)
                        .retrieve()
                        .body(String.class);
        assertThat(page101).contains("\"totalElements\":3");

        // Cross-tenant isolation: Company 202 sees ZERO evaluations from Company 101
        EvaluationSummaryResponse summary202 =
                client.get()
                        .uri("/api/v1/evaluations/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin202)
                        .retrieve()
                        .body(EvaluationSummaryResponse.class);
        assertThat(summary202).isNotNull();
        assertThat(summary202.companyId()).isEqualTo(202L);
        assertThat(summary202.totalCases()).isZero();
    }

    @Test
    void rejectsUnauthorizedUsersAndPathTraversalDatasets() throws Exception {
        String regularUser = issueAccessToken(101L, 55L, List.of("ORDER:READ"));
        String admin101 = issueAccessToken(101L, 1L, List.of("ROLE_ADMIN"));
        RestClient client = restClient();

        RestClientResponseException runForbidden =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () ->
                                client.post()
                                        .uri("/api/v1/evaluations/run")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + regularUser)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .body(new RunEvaluationRequest("failure-modes-v1", null))
                                        .retrieve()
                                        .toBodilessEntity());
        assertThat(runForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        RestClientResponseException listForbidden =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () ->
                                client.get()
                                        .uri("/api/v1/evaluations")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + regularUser)
                                        .retrieve()
                                        .toBodilessEntity());
        assertThat(listForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        assertThat(
                        auditLogRepository
                                .findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                                        101L, "EVALUATION_RUN_DENIED", Pageable.ofSize(10))
                                .getContent())
                .hasSize(1)
                .allSatisfy(log -> assertThat(log.getOutcome()).isEqualTo(AuditOutcome.DENIED));

        RestClientResponseException traversalBadRequest =
                catchThrowableOfType(
                        RestClientResponseException.class,
                        () ->
                                client.post()
                                        .uri("/api/v1/evaluations/run")
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin101)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .body(new RunEvaluationRequest("../application", null))
                                        .retrieve()
                                        .toBodilessEntity());
        assertThat(traversalBadRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private RestClient restClient() {
        return RestClient.builder().baseUrl("http://localhost:" + port).build();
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
                        .claim("tokenVersion", 1)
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
