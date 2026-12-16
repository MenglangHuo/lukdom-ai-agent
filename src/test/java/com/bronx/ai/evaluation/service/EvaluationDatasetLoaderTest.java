package com.bronx.ai.evaluation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.evaluation.dto.EvaluationDataset;
import com.bronx.ai.evaluation.dto.EvaluationTestCase;

/**
 * Unit tests verifying {@link EvaluationDatasetLoader} dataset integrity and path-traversal safety.
 */
class EvaluationDatasetLoaderTest {

    private final EvaluationDatasetLoader loader =
            new EvaluationDatasetLoader(JsonMapper.builder().build());

    @Test
    void loadsDefaultFailureModesDatasetCoveringAllTenCategories() {
        EvaluationDataset dataset = loader.load("failure-modes-v1");

        assertThat(dataset.datasetName()).isEqualTo("failure-modes-v1");
        assertThat(dataset.cases()).hasSizeGreaterThanOrEqualTo(20);

        Set<EvaluationCategory> coveredCategories =
                dataset.cases().stream()
                        .map(EvaluationTestCase::category)
                        .collect(Collectors.toSet());
        assertThat(coveredCategories).containsExactlyInAnyOrder(EvaluationCategory.values());
    }

    @Test
    void rejectsPathTraversalOrInvalidDatasetNames() {
        assertThatThrownBy(() -> loader.load("../application"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid datasetName");

        assertThatThrownBy(() -> loader.load("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    @Test
    void throwsResourceNotFoundForUnknownDataset() {
        assertThatThrownBy(() -> loader.load("non-existent-dataset-v99"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Evaluation dataset not found");
    }
}
