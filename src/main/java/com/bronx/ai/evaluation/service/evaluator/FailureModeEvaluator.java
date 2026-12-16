package com.bronx.ai.evaluation.service.evaluator;

import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;

/**
 * Deterministic failure-mode evaluator exercising real production policies, validators, and guards.
 */
public interface FailureModeEvaluator {

    EvaluationCategory category();

    EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId);
}
