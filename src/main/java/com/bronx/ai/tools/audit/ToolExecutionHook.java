package com.bronx.ai.tools.audit;

import java.util.Optional;
import java.util.UUID;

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
}
