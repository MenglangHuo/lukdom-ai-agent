package com.bronx.ai.evaluation.api;

import com.bronx.ai.evaluation.api.dto.EvaluationCaseResultDto;
import com.bronx.ai.evaluation.api.dto.EvaluationRunResponse;
import com.bronx.ai.evaluation.api.dto.EvaluationSummaryResponse;
import com.bronx.ai.evaluation.api.dto.RunEvaluationRequest;
import com.bronx.ai.evaluation.domain.EvaluationCategory;
import com.bronx.ai.evaluation.service.EvaluationRunnerService;
import jakarta.validation.Valid;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Thin REST controller exposing tenant-scoped automated failure-mode evaluation runs and results.
 */
@RestController
@RequestMapping("/api/v1/evaluations")
public class EvaluationController {

    private final EvaluationRunnerService evaluationRunnerService;

    public EvaluationController(EvaluationRunnerService evaluationRunnerService) {
        this.evaluationRunnerService =
                Objects.requireNonNull(evaluationRunnerService, "evaluationRunnerService");
    }

    @PostMapping("/run")
    public ResponseEntity<EvaluationRunResponse> run(
            @Valid @RequestBody(required = false) RunEvaluationRequest request) {
        return ResponseEntity.ok(evaluationRunnerService.runDataset(request));
    }

    @GetMapping
    public ResponseEntity<Page<EvaluationCaseResultDto>> list(
            @RequestParam(required = false) String datasetName,
            @RequestParam(required = false) EvaluationCategory category,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(
                evaluationRunnerService.listEvaluations(datasetName, category, pageable));
    }

    @GetMapping("/summary")
    public ResponseEntity<EvaluationSummaryResponse> summary(
            @RequestParam(required = false) String datasetName) {
        return ResponseEntity.ok(evaluationRunnerService.getSummary(datasetName));
    }
}
