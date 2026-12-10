package com.bronx.ai.evaluation.api.dto;

import com.bronx.ai.evaluation.domain.EvaluationCategory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Single persisted failure-mode evaluation test case outcome.
 */
public record EvaluationCaseResultDto(
        UUID id,
        String datasetName,
        String testCaseId,
        EvaluationCategory category,
        String provider,
        String modelName,
        boolean passed,
        BigDecimal score,
        Map<String, Object> metrics,
        String failureReason,
        Instant executedAt) {}
