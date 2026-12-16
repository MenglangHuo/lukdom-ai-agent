package com.bronx.ai.evaluation.dto;

import com.bronx.ai.evaluation.enums.EvaluationCategory;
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
