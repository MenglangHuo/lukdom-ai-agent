package com.bronx.ai.approval.entity;

import com.bronx.ai.tools.enums.ToolRiskLevel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;
import com.bronx.ai.approval.enums.ApprovalStatus;

/**
 * JPA entity mapped to {@code ai_approvals} tracking human-in-the-loop approval gates.
 */
@Entity
@Table(name = "ai_approvals")
public class AiApproval {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private long companyId;

    @Column(name = "run_id", nullable = false, updatable = false)
    private UUID runId;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private long requestedBy;

    @Column(name = "decided_by")
    private Long decidedBy;

    @Column(name = "action_type", nullable = false, length = 120)
    private String actionType;

    @Enumerated(EnumType.STRING)
    @Column(name = "risk_level", nullable = false, length = 32)
    private ToolRiskLevel riskLevel;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private ApprovalStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "proposed_payload", nullable = false, columnDefinition = "jsonb")
    private String proposedPayload;

    @Column(name = "decision_reason", columnDefinition = "TEXT")
    private String decisionReason;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AiApproval() {}

    public AiApproval(
            long companyId,
            UUID runId,
            long requestedBy,
            String actionType,
            ToolRiskLevel riskLevel,
            String proposedPayload,
            Instant expiresAt
    ) {
        this.companyId = companyId;
        this.runId = runId;
        this.requestedBy = requestedBy;
        this.actionType = actionType;
        this.riskLevel = riskLevel;
        this.status = ApprovalStatus.PENDING;
        this.proposedPayload = proposedPayload;
        this.expiresAt = expiresAt;
    }

    @PrePersist
    void prePersist() {
        if (this.status == null) {
            this.status = ApprovalStatus.PENDING;
        }
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public long getCompanyId() {
        return companyId;
    }

    public UUID getRunId() {
        return runId;
    }

    public long getRequestedBy() {
        return requestedBy;
    }

    public Long getDecidedBy() {
        return decidedBy;
    }

    public String getActionType() {
        return actionType;
    }

    public ToolRiskLevel getRiskLevel() {
        return riskLevel;
    }

    public ApprovalStatus getStatus() {
        return status;
    }

    public String getProposedPayload() {
        return proposedPayload;
    }

    public String getDecisionReason() {
        return decisionReason;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void approve(long approverUserId, String reason, Instant now) {
        this.status = ApprovalStatus.APPROVED;
        this.decidedBy = approverUserId;
        this.decisionReason = reason;
        this.decidedAt = now;
    }

    public void reject(long approverUserId, String reason, Instant now) {
        this.status = ApprovalStatus.REJECTED;
        this.decidedBy = approverUserId;
        this.decisionReason = reason;
        this.decidedAt = now;
    }

    public void cancel(long actorUserId, String reason, Instant now) {
        this.status = ApprovalStatus.CANCELLED;
        this.decidedBy = actorUserId;
        this.decisionReason = reason;
        this.decidedAt = now;
    }

    public void expire(String reason, Instant now) {
        this.status = ApprovalStatus.EXPIRED;
        this.decisionReason = reason;
        this.decidedAt = now;
    }
}
