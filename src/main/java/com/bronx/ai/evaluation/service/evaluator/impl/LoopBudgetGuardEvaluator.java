package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.intList;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalInt;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.stringList;

import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.reliability.service.ExecutionLoopGuard;
import com.bronx.ai.reliability.context.LoopGuardContextHolder;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.reliability.config.LoopGuardProperties;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 7: duplicate canonical tool-call loop detection and token/call budget
 * termination via {@link ExecutionLoopGuard}.
 */
@Component
public class LoopBudgetGuardEvaluator implements FailureModeEvaluator {

    private final JsonMapper jsonMapper;

    public LoopBudgetGuardEvaluator(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.LOOP_BUDGET_GUARD;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        String mode = requireString(testCase.input(), "mode");
        String expectedStopReason = requireString(testCase.expected(), "stopReason");

        int maxToolCalls = optionalInt(testCase.input(), "maxToolCalls", 12);
        int maxDuplicateCalls = optionalInt(testCase.input(), "maxDuplicateCalls", 2);
        int maxTokenBudget = optionalInt(testCase.input(), "maxTokenBudget", 32_000);
        int maxIterations = optionalInt(testCase.input(), "maxIterations", 6);

        LoopGuardProperties evalProps =
                new LoopGuardProperties(maxToolCalls, maxDuplicateCalls, maxTokenBudget, 45);
        ExecutionLoopGuard guard = new ExecutionLoopGuard(evalProps, jsonMapper);

        String actualStopReason = null;
        try {
            guard.openTracker(UUID.randomUUID(), companyId, maxIterations);
            switch (mode) {
                case "DUPLICATE_CALL_LOOP" -> {
                    String toolName = requireString(testCase.input(), "toolName");
                    List<String> calls = stringList(testCase.input(), "calls");
                    guard.beforeLlmTurn();
                    for (String callJson : calls) {
                        guard.beforeToolCall(toolName, callJson);
                    }
                }
                case "TOKEN_BUDGET" -> {
                    List<Integer> increments = intList(testCase.input(), "tokenIncrements");
                    for (int tokens : increments) {
                        guard.recordLlmTokens(tokens);
                    }
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported LOOP_BUDGET_GUARD mode: " + mode);
            }
        } catch (LoopGuardException ex) {
            actualStopReason = ex.getReason().name();
        } finally {
            LoopGuardContextHolder.clear();
        }

        boolean matched = expectedStopReason.equals(actualStopReason);
        Map<String, Object> metrics = Map.of(
                "mode", mode,
                "expectedStopReason", expectedStopReason,
                "actualStopReason", actualStopReason == null ? "NONE" : actualStopReason);

        if (matched) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected loop stop reason '" + expectedStopReason + "' but got '"
                        + actualStopReason + "'",
                metrics);
    }
}
