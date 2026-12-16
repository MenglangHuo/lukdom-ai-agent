package com.bronx.ai.agent.dto;

import com.bronx.ai.agent.enums.AgentRunState;
import java.time.Instant;
import java.util.UUID;

/**
 * Server-Sent Event (SSE) payload streamed to dashboard clients during an agent run.
 */
public record AgentRunEventDto(
        UUID runId,
        long companyId,
        String eventType,
        AgentRunState state,
        String stepType,
        String message,
        UUID pendingApprovalId,
        AgentRunResponse run,
        Instant timestamp) {}
