package com.bronx.ai.evaluation.api.dto;

import com.bronx.ai.evaluation.domain.EvaluationCategory;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Request payload to trigger a tenant-scoped failure-mode evaluation dataset run.
 */
public record RunEvaluationRequest(
        @Size(max = 120) String datasetName,
        List<EvaluationCategory> categories) {}
