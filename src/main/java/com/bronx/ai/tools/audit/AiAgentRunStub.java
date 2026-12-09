package com.bronx.ai.tools.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Lightweight JPA mapping for {@code ai_agent_runs} used to anchor standalone
 * tool executions prior to Project 03 (State Machine).
 */
@Entity
@Table(name = "ai_agent_runs")
public class AiAgentRunStub {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private long companyId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private long userId;

    @Column(name = "state", nullable = false, length = 32)
    private String state;

    @Column(name = "intent", length = 100)
    private String intent;

    @Column(name = "verification_status", nullable = false, length = 32)
    private String verificationStatus;

    @Column(name = "iteration_count", nullable = false)
    private int iterationCount;

    @Column(name = "tool_call_count", nullable = false)
    private int toolCallCount;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AiAgentRunStub() {}

    public AiAgentRunStub(long companyId, long userId, String state, String intent) {
        this.companyId = companyId;
        this.userId = userId;
        this.state = state;
        this.intent = intent;
        this.verificationStatus = "NOT_REQUIRED";
        this.iterationCount = 0;
        this.toolCallCount = 1;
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

    public void setState(String state) {
        this.state = state;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }
}
