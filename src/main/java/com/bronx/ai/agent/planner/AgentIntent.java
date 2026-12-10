package com.bronx.ai.agent.planner;

/**
 * Classified user intent controlling least-privilege tool exposure for an agent run.
 */
public enum AgentIntent {
    GENERAL_CHAT(false),
    CRM_QA(false),
    ANALYTICS_REPORTING(false),
    ORDER_MUTATION(true),
    FINANCIAL_MUTATION(true);

    private final boolean allowsWrites;

    AgentIntent(boolean allowsWrites) {
        this.allowsWrites = allowsWrites;
    }

    public boolean allowsWrites() {
        return allowsWrites;
    }
}
