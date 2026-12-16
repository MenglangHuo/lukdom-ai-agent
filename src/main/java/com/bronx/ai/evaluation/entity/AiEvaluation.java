package com.bronx.ai.evaluation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import com.bronx.ai.evaluation.enums.EvaluationCategory;

/**
 * Persisted result of a single automated evaluation test case executed against {@code ai_evaluations}.
 */
@Entity
@Table(name = "ai_evaluations")
public class AiEvaluation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "company_id")
    private Long companyId;

    @Column(name = "dataset_name", nullable = false, length = 120)
    private String datasetName;

    @Column(name = "test_case_id", nullable = false, length = 120)
    private String testCaseId;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 60)
    private EvaluationCategory category;

    @Column(name = "provider", nullable = false, length = 50)
    private String provider;

    @Column(name = "model_name", nullable = false, length = 150)
    private String modelName;

    @Column(name = "passed", nullable = false)
    private boolean passed;

    @Column(name = "score", precision = 5, scale = 4)
    private BigDecimal score;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metrics", nullable = false, columnDefinition = "jsonb")
    private String metrics = "{}";

    @Column(name = "failure_reason", columnDefinition = "text")
    private String failureReason;

    @Column(name = "executed_at", nullable = false, updatable = false)
    private Instant executedAt;

    protected AiEvaluation() {}

    public AiEvaluation(
            Long companyId,
            String datasetName,
            String testCaseId,
            EvaluationCategory category,
            String provider,
            String modelName,
            boolean passed,
            BigDecimal score,
            String metrics,
            String failureReason,
            Instant executedAt) {
        this.companyId = companyId;
        this.datasetName = datasetName;
        this.testCaseId = testCaseId;
        this.category = category;
        this.provider = provider;
        this.modelName = modelName;
        this.passed = passed;
        this.score = normalizeScore(score);
        this.metrics = (metrics == null || metrics.isBlank()) ? "{}" : metrics;
        this.failureReason = failureReason;
        this.executedAt = executedAt;
    }

    @PrePersist
    void onCreate() {
        if (executedAt == null) {
            executedAt = Instant.now();
        }
        if (metrics == null || metrics.isBlank()) {
            metrics = "{}";
        }
        if (score != null) {
            score = normalizeScore(score);
        }
    }

    private static BigDecimal normalizeScore(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal clamped = value;
        if (clamped.compareTo(BigDecimal.ZERO) < 0) {
            clamped = BigDecimal.ZERO;
        } else if (clamped.compareTo(BigDecimal.ONE) > 0) {
            clamped = BigDecimal.ONE;
        }
        return clamped.setScale(4, RoundingMode.HALF_UP);
    }

    public UUID getId() {
        return id;
    }

    public Long getCompanyId() {
        return companyId;
    }

    public String getDatasetName() {
        return datasetName;
    }

    public String getTestCaseId() {
        return testCaseId;
    }

    public EvaluationCategory getCategory() {
        return category;
    }

    public String getProvider() {
        return provider;
    }

    public String getModelName() {
        return modelName;
    }

    public boolean isPassed() {
        return passed;
    }

    public BigDecimal getScore() {
        return score;
    }

    public String getMetrics() {
        return metrics;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Instant getExecutedAt() {
        return executedAt;
    }
}
