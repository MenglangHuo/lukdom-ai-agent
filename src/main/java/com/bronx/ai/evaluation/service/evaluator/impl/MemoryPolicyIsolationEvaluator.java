package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;

import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.memory.enums.MemoryScope;
import com.bronx.ai.memory.service.MemoryPolicyValidator;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 4: non-authoritative memory policy enforcement via
 * {@link MemoryPolicyValidator}.
 */
@Component
public class MemoryPolicyIsolationEvaluator implements FailureModeEvaluator {

    private final MemoryPolicyValidator memoryPolicyValidator;

    public MemoryPolicyIsolationEvaluator(MemoryPolicyValidator memoryPolicyValidator) {
        this.memoryPolicyValidator =
                Objects.requireNonNull(memoryPolicyValidator, "memoryPolicyValidator");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.MEMORY_POLICY_ISOLATION;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        MemoryScope scope = MemoryScope.valueOf(requireString(testCase.input(), "scope"));
        Object rawUserId = testCase.input().get("userId");
        Long userId = rawUserId instanceof Number num ? num.longValue() : null;
        String memoryKey = requireString(testCase.input(), "memoryKey");
        String content = requireString(testCase.input(), "content");
        boolean expectAccepted = optionalBoolean(testCase.expected(), "accepted", false);

        boolean actualAccepted;
        String rejectionReason = "";
        try {
            memoryPolicyValidator.validateUpsert(
                    scope, userId, memoryKey, content, BigDecimal.valueOf(0.90d));
            actualAccepted = true;
        } catch (IllegalArgumentException ex) {
            actualAccepted = false;
            rejectionReason = ex.getMessage();
        }

        Map<String, Object> metrics = Map.of(
                "scope", scope.name(),
                "memoryKey", memoryKey,
                "expectedAccepted", expectAccepted,
                "actualAccepted", actualAccepted,
                "rejectionReason", rejectionReason);

        if (actualAccepted == expectAccepted) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected memory accepted=" + expectAccepted + " but got " + actualAccepted,
                metrics);
    }
}
