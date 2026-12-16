package com.bronx.ai.agent.dto;

import com.bronx.ai.context.service.ContextBuilder;

import java.util.List;

/**
 * Checkpoint snapshot persisted for {@code CONTEXT_RETRIEVAL} steps in {@code ai_agent_steps}.
 */
public record ContextCheckpointSnapshot(
        String systemPrompt,
        String userPrompt,
        List<ContextBuilder.Citation> citations,
        List<String> injectionWarnings,
        int retrievedChunkCount
) {}
