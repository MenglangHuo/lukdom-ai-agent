package com.bronx.ai.evaluation.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Tenant-scoped summary metrics across recent evaluation executions.
 */
public record EvaluationSummaryResponse(
        long companyId,
        String datasetName,
        long totalCases,
        long passedCases,
        long failedCases,
        BigDecimal averageScore,
        BigDecimal passRate,
        Instant latestExecutedAt,
        List<CategorySummaryDto> categories) {}
