package com.bronx.ai.agent.dto;

import com.bronx.ai.agent.entity.AiAgentRun;

/**
 * Outcome returned by {@code AgentOrchestrator} indicating whether a run was newly executed
 * or replayed via idempotency key.
 */
public record AgentOrchestrationResult(AiAgentRun run, boolean replayedFromIdempotency) {}
