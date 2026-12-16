package com.bronx.ai.agent.dto;

/**
 * Checkpoint snapshot persisted for {@code LLM_SYNTHESIS} steps in {@code ai_agent_steps}.
 */
public record SynthesisCheckpointSnapshot(
        String answer,
        String provider,
        String model,
        Integer promptTokens,
        Integer completionTokens
) {}
