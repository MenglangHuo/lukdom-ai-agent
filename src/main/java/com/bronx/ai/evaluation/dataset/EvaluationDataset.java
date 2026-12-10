package com.bronx.ai.evaluation.dataset;

import java.util.List;

/**
 * Versioned regression dataset containing structured failure-mode evaluation test cases.
 */
public record EvaluationDataset(
        String datasetName,
        String version,
        String description,
        List<EvaluationTestCase> cases) {

    public EvaluationDataset {
        cases = cases == null ? List.of() : List.copyOf(cases);
    }
}
