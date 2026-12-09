package com.bronx.ai.agent.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Persistent lifecycle states for an agent execution run ({@code ai_agent_runs.state}).
 * Transitions are strictly enforced so writes cannot bypass {@link #VERIFYING} or mutate
 * terminal runs.
 */
public enum AgentRunState {

    NEW,
    PLANNING,
    WAITING_APPROVAL,
    EXECUTING,
    VERIFYING,
    COMPLETED,
    FAILED;

    public Set<AgentRunState> allowedTransitions() {
        return switch (this) {
            case NEW -> EnumSet.of(PLANNING, FAILED);
            case PLANNING -> EnumSet.of(WAITING_APPROVAL, EXECUTING, FAILED);
            case WAITING_APPROVAL -> EnumSet.of(EXECUTING, FAILED);
            case EXECUTING -> EnumSet.of(VERIFYING, WAITING_APPROVAL, FAILED);
            case VERIFYING -> EnumSet.of(COMPLETED, FAILED);
            case COMPLETED, FAILED -> EnumSet.noneOf(AgentRunState.class);
        };
    }

    public boolean canTransitionTo(AgentRunState target) {
        return target != null && allowedTransitions().contains(target);
    }

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED;
    }

    public boolean isRecoverable() {
        return this == PLANNING || this == EXECUTING || this == VERIFYING;
    }
}
