package com.bronx.ai.evaluation.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Aggregated result returned after running an evaluation dataset suite for a tenant.
 */
public record EvaluationRunResponse(
        long companyId,
        String datasetName,
        String provider,
        String modelName,
        int totalCases,
        int passedCases,
        int failedCases,
        BigDecimal averageScore,
        BigDecimal passRate,
        boolean thresholdMet,
        Instant executedAt,
        List<EvaluationCaseResultDto> results) {}
