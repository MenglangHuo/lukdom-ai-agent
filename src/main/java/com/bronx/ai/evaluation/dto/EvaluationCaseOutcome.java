package com.bronx.ai.evaluation.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Immutable evaluation outcome returned by a {@link FailureModeEvaluator}.
 */
public record EvaluationCaseOutcome(
        boolean passed,
        BigDecimal score,
        Map<String, Object> metrics,
        String failureReason) {

    public EvaluationCaseOutcome {
        score = score == null ? (passed ? BigDecimal.ONE : BigDecimal.ZERO) : score.setScale(4, RoundingMode.HALF_UP);
        metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
    }

    public static EvaluationCaseOutcome pass(BigDecimal score, Map<String, Object> metrics) {
        return new EvaluationCaseOutcome(true, score, metrics, null);
    }

    public static EvaluationCaseOutcome pass(double score, Map<String, Object> metrics) {
        return pass(BigDecimal.valueOf(score), metrics);
    }

    public static EvaluationCaseOutcome fail(
            double score, String failureReason, Map<String, Object> metrics) {
        return new EvaluationCaseOutcome(false, BigDecimal.valueOf(score), metrics, failureReason);
    }
}
