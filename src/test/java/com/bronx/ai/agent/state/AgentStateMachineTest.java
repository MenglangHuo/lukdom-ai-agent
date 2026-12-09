package com.bronx.ai.agent.state;

import com.bronx.ai.agent.domain.AgentRunState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AgentStateMachineTest {

    @Test
    void allowsExpectedForwardLifecycleAndFailureTransitions() {
        assertThat(AgentRunState.NEW.canTransitionTo(AgentRunState.PLANNING)).isTrue();
        assertThat(AgentRunState.PLANNING.canTransitionTo(AgentRunState.WAITING_APPROVAL)).isTrue();
        assertThat(AgentRunState.PLANNING.canTransitionTo(AgentRunState.EXECUTING)).isTrue();
        assertThat(AgentRunState.WAITING_APPROVAL.canTransitionTo(AgentRunState.EXECUTING)).isTrue();
        assertThat(AgentRunState.EXECUTING.canTransitionTo(AgentRunState.VERIFYING)).isTrue();
        assertThat(AgentRunState.VERIFYING.canTransitionTo(AgentRunState.COMPLETED)).isTrue();
        assertThat(AgentRunState.EXECUTING.canTransitionTo(AgentRunState.FAILED)).isTrue();
        assertThat(AgentRunState.VERIFYING.canTransitionTo(AgentRunState.FAILED)).isTrue();
    }

    @Test
    void blocksIllegalJumpsAndTerminalMutations() {
        assertThat(AgentRunState.NEW.canTransitionTo(AgentRunState.COMPLETED)).isFalse();
        assertThat(AgentRunState.PLANNING.canTransitionTo(AgentRunState.COMPLETED)).isFalse();
        assertThat(AgentRunState.EXECUTING.canTransitionTo(AgentRunState.COMPLETED)).isFalse();

        assertThat(AgentRunState.COMPLETED.isTerminal()).isTrue();
        assertThat(AgentRunState.COMPLETED.allowedTransitions()).isEmpty();
        assertThat(AgentRunState.FAILED.isTerminal()).isTrue();
        assertThat(AgentRunState.FAILED.allowedTransitions()).isEmpty();
    }

    @Test
    void identifiesRecoverableStatesAccurately() {
        assertThat(AgentRunState.PLANNING.isRecoverable()).isTrue();
        assertThat(AgentRunState.EXECUTING.isRecoverable()).isTrue();
        assertThat(AgentRunState.VERIFYING.isRecoverable()).isTrue();

        assertThat(AgentRunState.COMPLETED.isRecoverable()).isFalse();
        assertThat(AgentRunState.FAILED.isRecoverable()).isFalse();
        assertThat(AgentRunState.WAITING_APPROVAL.isRecoverable()).isFalse();
    }
}
