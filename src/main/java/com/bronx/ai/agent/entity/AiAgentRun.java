package com.bronx.ai.agent.entity;

import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * Persistent execution state entity for {@code ai_agent_runs}.
 */
@Entity
@Table(name = "ai_agent_runs")
public class AiAgentRun {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private long companyId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private long userId;

    @Column(name = "conversation_id")
    private UUID conversationId;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private AgentRunState state;

    @Column(name = "intent", length = 100)
    private String intent;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false, length = 32)
    private AgentVerificationStatus verificationStatus;

    @Column(name = "iteration_count", nullable = false)
    private int iterationCount;

    @Column(name = "tool_call_count", nullable = false)
    private int toolCallCount;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_payload", nullable = false, columnDefinition = "jsonb")
    private String requestPayload = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_payload", columnDefinition = "jsonb")
    private String responsePayload;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "trace_id", length = 64)
    private String traceId;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AiAgentRun() {}

    public AiAgentRun(
            long companyId,
            long userId,
            UUID conversationId,
            String idempotencyKey,
            String requestPayload
    ) {
        this.companyId = companyId;
        this.userId = userId;
        this.conversationId = conversationId;
        this.idempotencyKey = idempotencyKey;
        this.state = AgentRunState.NEW;
        this.verificationStatus = AgentVerificationStatus.NOT_REQUIRED;
        this.iterationCount = 0;
        this.toolCallCount = 0;
        this.requestPayload = requestPayload != null ? requestPayload : "{}";
        this.startedAt = Instant.now();
    }

    @PrePersist
    void onPrePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onPreUpdate() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public long getCompanyId() {
        return companyId;
    }

    public long getUserId() {
        return userId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public void setConversationId(UUID conversationId) {
        this.conversationId = conversationId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public AgentRunState getState() {
        return state;
    }

    public void setState(AgentRunState state) {
        this.state = state;
    }

    public String getIntent() {
        return intent;
    }

    public void setIntent(String intent) {
        this.intent = intent;
    }

    public AgentVerificationStatus getVerificationStatus() {
        return verificationStatus;
    }

    public void setVerificationStatus(AgentVerificationStatus verificationStatus) {
        this.verificationStatus = verificationStatus;
    }

    public int getIterationCount() {
        return iterationCount;
    }

    public void incrementIterationCount() {
        this.iterationCount += 1;
    }

    public int getToolCallCount() {
        return toolCallCount;
    }

    public void incrementToolCallCount() {
        this.toolCallCount += 1;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getRequestPayload() {
        return requestPayload;
    }

    public String getResponsePayload() {
        return responsePayload;
    }

    public void setResponsePayload(String responsePayload) {
        this.responsePayload = responsePayload;
    }

    public long getVersion() {
        return version;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
