package com.bronx.ai.evaluation.evaluator;

import com.bronx.ai.evaluation.dataset.EvaluationTestCase;
import com.bronx.ai.evaluation.domain.EvaluationCategory;

/**
 * Deterministic failure-mode evaluator exercising real production policies, validators, and guards.
 */
public interface FailureModeEvaluator {

    EvaluationCategory category();

    EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId);
}
