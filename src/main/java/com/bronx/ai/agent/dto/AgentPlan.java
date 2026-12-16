package com.bronx.ai.agent.dto;

import com.bronx.ai.agent.enums.AgentIntent;
import java.util.Set;

/**
 * Immutable validated execution plan produced before any LLM tool-calling turn.
 */
public record AgentPlan(
        AgentIntent intent,
        Set<String> allowedTools,
        boolean writesPermitted,
        boolean confirmationRequired,
        String confirmationPrompt) {

    public AgentPlan {
        allowedTools = allowedTools == null ? Set.of() : Set.copyOf(allowedTools);
    }
}
