package com.bronx.ai.evaluation.dataset;

import com.bronx.ai.evaluation.domain.EvaluationCategory;
import java.util.Map;

/**
 * Single repeatable benchmark test case loaded from a versioned evaluation dataset.
 */
public record EvaluationTestCase(
        String id,
        EvaluationCategory category,
        String description,
        Map<String, Object> input,
        Map<String, Object> expected) {

    public EvaluationTestCase {
        input = input == null ? Map.of() : Map.copyOf(input);
        expected = expected == null ? Map.of() : Map.copyOf(expected);
    }
}
