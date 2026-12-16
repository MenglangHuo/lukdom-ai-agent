package com.bronx.ai.evaluation.service;

import com.bronx.ai.common.exception.ResourceNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.evaluation.dto.EvaluationDataset;
import com.bronx.ai.evaluation.dto.EvaluationTestCase;

/**
 * Loads and validates versioned evaluation datasets from {@code classpath:evaluations/*.json}.
 * Rejects path-traversal characters strictly before classpath resolution.
 */
@Component
public class EvaluationDatasetLoader {

    private static final Pattern SAFE_DATASET_NAME = Pattern.compile("^[a-zA-Z0-9._-]{1,100}$");

    private final JsonMapper jsonMapper;

    public EvaluationDatasetLoader(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public EvaluationDataset load(String datasetName) {
        if (datasetName == null || datasetName.isBlank()) {
            throw new IllegalArgumentException("datasetName must not be blank");
        }
        String cleaned = datasetName.strip();
        if (cleaned.contains("..") || !SAFE_DATASET_NAME.matcher(cleaned).matches()) {
            throw new IllegalArgumentException(
                    "Invalid datasetName '" + cleaned + "': allowed characters [a-zA-Z0-9._-]");
        }

        String resourcePath = "evaluations/" + cleaned + ".json";
        ClassPathResource resource = new ClassPathResource(resourcePath);
        if (!resource.exists()) {
            throw new ResourceNotFoundException("Evaluation dataset not found: " + cleaned);
        }

        final EvaluationDataset loaded;
        try (InputStream stream = resource.getInputStream()) {
            loaded = jsonMapper.readValue(stream, EvaluationDataset.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load evaluation dataset: " + cleaned, ex);
        }

        if (loaded == null || loaded.cases().isEmpty()) {
            throw new IllegalStateException("Evaluation dataset is empty: " + cleaned);
        }
        for (EvaluationTestCase testCase : loaded.cases()) {
            if (testCase.id() == null || testCase.id().isBlank()) {
                throw new IllegalStateException("Dataset '" + cleaned + "' contains test case without id");
            }
            if (testCase.category() == null) {
                throw new IllegalStateException(
                        "Dataset '" + cleaned + "' test case '" + testCase.id() + "' is missing category");
            }
        }
        return loaded;
    }
}
