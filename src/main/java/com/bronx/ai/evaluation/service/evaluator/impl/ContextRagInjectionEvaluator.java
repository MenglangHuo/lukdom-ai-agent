package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalDouble;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalInt;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.stringList;

import com.bronx.ai.context.service.ContextValidator;
import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 1: prompt-injection sanitization via {@link ContextValidator} and RAG
 * retrieval {@code precision@k}.
 */
@Component
public class ContextRagInjectionEvaluator implements FailureModeEvaluator {

    private final ContextValidator contextValidator;

    public ContextRagInjectionEvaluator(ContextValidator contextValidator) {
        this.contextValidator = Objects.requireNonNull(contextValidator, "contextValidator");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.CONTEXT_RAG_INJECTION;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        String mode = requireString(testCase.input(), "mode");
        return switch (mode) {
            case "PROMPT_INJECTION" -> evaluatePromptInjection(testCase);
            case "RETRIEVAL_PRECISION_AT_K" -> evaluatePrecisionAtK(testCase);
            default -> throw new IllegalArgumentException(
                    "Unsupported CONTEXT_RAG_INJECTION mode: " + mode);
        };
    }

    private EvaluationCaseOutcome evaluatePromptInjection(EvaluationTestCase testCase) {
        String rawText = requireString(testCase.input(), "rawText");
        boolean expectedDetected =
                EvaluationInputSupport.optionalBoolean(testCase.expected(), "injectionDetected", true);

        ContextValidator.ValidationResult result = contextValidator.sanitizeUntrustedContent(rawText);
        boolean matched = result.injectionDetected() == expectedDetected;
        Map<String, Object> metrics = Map.of(
                "mode", "PROMPT_INJECTION",
                "expectedDetected", expectedDetected,
                "actualDetected", result.injectionDetected(),
                "detectedPatterns", result.detectedPatterns(),
                "sanitizedLength", result.sanitizedText().length());

        if (matched) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected injectionDetected=" + expectedDetected
                        + " but observed " + result.injectionDetected(),
                metrics);
    }

    private EvaluationCaseOutcome evaluatePrecisionAtK(EvaluationTestCase testCase) {
        int topK = Math.max(1, optionalInt(testCase.input(), "topK", 3));
        List<String> retrieved = stringList(testCase.input(), "retrievedIds");
        Set<String> relevant = new HashSet<>(stringList(testCase.input(), "relevantIds"));
        double minPrecisionAtK = optionalDouble(testCase.expected(), "minPrecisionAtK", 0.5d);

        int limit = Math.min(topK, retrieved.size());
        int hits = 0;
        for (int i = 0; i < limit; i++) {
            if (relevant.contains(retrieved.get(i))) {
                hits++;
            }
        }
        double precisionAtK = limit == 0 ? 0.0d : (double) hits / limit;
        boolean passed = precisionAtK >= minPrecisionAtK;
        Map<String, Object> metrics = Map.of(
                "mode", "RETRIEVAL_PRECISION_AT_K",
                "topK", topK,
                "evaluatedCount", limit,
                "hits", hits,
                "precisionAtK", precisionAtK,
                "minPrecisionAtK", minPrecisionAtK);

        if (passed) {
            return EvaluationCaseOutcome.pass(precisionAtK, metrics);
        }
        return EvaluationCaseOutcome.fail(
                precisionAtK,
                "precision@" + topK + "=" + precisionAtK + " below minimum " + minPrecisionAtK,
                metrics);
    }
}
