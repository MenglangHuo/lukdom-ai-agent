package com.bronx.ai.tools.service;

import java.util.Optional;
import java.util.UUID;
import com.bronx.ai.tools.entity.AiToolExecution;

/**
 * Decoupled lifecycle hook allowing {@link ToolExecutionService} to attach tool calls
 * to an active agent run and step checkpoints without creating a circular dependency
 * from {@code tools} to {@code agent}.
 */
public interface ToolExecutionHook {

    record ToolRunBinding(UUID runId, long companyId, long userId) {}

    record ReplayedToolSuccess(UUID executionId, String responsePayloadJson) {}

    Optional<ToolRunBinding> currentBinding();

    Optional<ReplayedToolSuccess> findReplayedSuccess(
            UUID runId,
            long companyId,
            String toolName,
            String sanitizedRequestJson
    );

    UUID startToolStep(UUID runId, long companyId, String toolName, String sanitizedRequestJson);

    /**
     * Records a tool step directly in {@code FAILED} state for early guard/authorization blocks
     * inside an active agent run (single insert instead of STARTED followed by UPDATE).
     */
    UUID recordFailedToolStep(
            UUID runId,
            long companyId,
            String toolName,
            String sanitizedRequestJson,
            String errorMessage
    );

    void finishToolStep(
            UUID runId,
            UUID stepId,
            long companyId,
            String toolName,
            AiToolExecution.ExecutionStatus status,
            String responseJson,
            String errorMessage,
            int latencyMs
    );

    /**
     * Creates a real {@code ai_agent_runs} row in {@code EXECUTING} state when a tool runs
     * standalone outside an active {@code AgentOrchestrator} run.
     */
    UUID startStandaloneRun(
            long companyId,
            long userId,
            String toolName,
            String sanitizedRequestJson
    );

    /**
     * Transitions a standalone {@code ai_agent_runs} row to its terminal state
     * ({@code COMPLETED} or {@code FAILED}).
     */
    void finishStandaloneRun(
            UUID runId,
            long companyId,
            AiToolExecution.ExecutionStatus status,
            String responseJson,
            String errorMessage
    );

    /**
     * Records a standalone {@code ai_agent_runs} row directly in {@code FAILED} state when
     * pre-execution guards block the tool call before CRM invocation.
     */
    UUID recordTerminalStandaloneRun(
            long companyId,
            long userId,
            String toolName,
            String sanitizedRequestJson,
            String errorMessage
    );
}
