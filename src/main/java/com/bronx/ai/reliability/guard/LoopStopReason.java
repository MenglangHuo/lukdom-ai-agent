package com.bronx.ai.reliability.guard;

/**
 * Deterministic termination reasons emitted by {@link ExecutionLoopGuard}.
 */
public enum LoopStopReason {
    MAX_ITERATIONS_EXCEEDED,
    MAX_TOOL_CALLS_EXCEEDED,
    DUPLICATE_TOOL_LOOP,
    TOKEN_BUDGET_EXCEEDED,
    RUN_TIMEOUT_EXCEEDED
}
