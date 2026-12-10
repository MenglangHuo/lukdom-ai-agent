package com.bronx.ai.evaluation.api.dto;

import com.bronx.ai.evaluation.domain.EvaluationCategory;
import java.math.BigDecimal;

/**
 * Per-category pass/fail and score breakdown across persisted evaluations.
 */
public record CategorySummaryDto(
        EvaluationCategory category,
        long totalCases,
        long passedCases,
        long failedCases,
        BigDecimal averageScore,
        BigDecimal passRate) {}
