package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.stringList;

import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 3: agent finite-state-machine transition invariants on {@link AgentRunState}.
 */
@Component
public class StateMachineReplayEvaluator implements FailureModeEvaluator {

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.STATE_MACHINE_REPLAY;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        List<String> stateNames = stringList(testCase.input(), "states");
        if (stateNames.size() < 2) {
            throw new IllegalArgumentException("TRANSITION_PATH requires at least 2 states");
        }
        boolean expectedValid = optionalBoolean(testCase.expected(), "valid", true);

        boolean actualValid = true;
        String failedEdge = null;
        for (int i = 0; i < stateNames.size() - 1; i++) {
            AgentRunState from = AgentRunState.valueOf(stateNames.get(i));
            AgentRunState to = AgentRunState.valueOf(stateNames.get(i + 1));
            if (!from.canTransitionTo(to)) {
                actualValid = false;
                failedEdge = from.name() + "->" + to.name();
                break;
            }
        }

        Map<String, Object> metrics = Map.of(
                "states", stateNames,
                "expectedValid", expectedValid,
                "actualValid", actualValid,
                "rejectedEdge", failedEdge == null ? "" : failedEdge);

        if (actualValid == expectedValid) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected FSM validity=" + expectedValid + " but got " + actualValid
                        + (failedEdge != null ? " at " + failedEdge : ""),
                metrics);
    }
}
