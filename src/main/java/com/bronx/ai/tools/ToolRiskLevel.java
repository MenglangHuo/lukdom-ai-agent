package com.bronx.ai.tools;

/**
 * Risk classification aligned with {@code ai_tool_executions.risk_level} constraint.
 */
public enum ToolRiskLevel {
    READ_ONLY,
    LOW_RISK_WRITE,
    HIGH_RISK_WRITE,
    FINANCIAL_MUTATION
}
