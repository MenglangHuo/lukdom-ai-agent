package com.bronx.ai.agent.domain;

public enum AgentStepType {
    CONTEXT_RETRIEVAL,
    PLAN,
    TOOL_CALL,
    APPROVAL_REQUEST,
    LLM_SYNTHESIS,
    VERIFICATION_CHECK
}
