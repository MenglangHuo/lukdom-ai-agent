package com.bronx.ai.agent.state;

import com.bronx.ai.agent.domain.AgentStepType;
import com.bronx.ai.agent.domain.AiAgentStep;
import com.bronx.ai.tools.audit.AiToolExecution;
import com.bronx.ai.tools.audit.ToolExecutionHook;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Bridges {@code com.bronx.ai.tools.audit.ToolExecutionService} to the active
 * {@code AiAgentRun} and {@code ai_agent_steps} without introducing a dependency
 * from {@code tools} onto {@code agent}.
 */
@Component
public class AgentToolExecutionHook implements ToolExecutionHook {

    private final StepCheckpointService checkpointService;
    private final AgentStateMachine stateMachine;

    public AgentToolExecutionHook(
            StepCheckpointService checkpointService,
            AgentStateMachine stateMachine
    ) {
        this.checkpointService = checkpointService;
        this.stateMachine = stateMachine;
    }

    @Override
    public Optional<ToolRunBinding> currentBinding() {
        return AgentRunContextHolder.getOptional()
                .map(ctx -> new ToolRunBinding(ctx.runId(), ctx.companyId(), ctx.userId()));
    }

    @Override
    public Optional<ReplayedToolSuccess> findReplayedSuccess(
            UUID runId,
            long companyId,
            String toolName,
            String sanitizedRequestJson
    ) {
        return AgentRunContextHolder.getOptional()
                .filter(ctx -> ctx.runId().equals(runId) && ctx.companyId() == companyId)
                .flatMap(ctx -> ctx.consumeReplay(toolName, sanitizedRequestJson));
    }

    @Override
    public UUID startToolStep(
            UUID runId,
            long companyId,
            String toolName,
            String sanitizedRequestJson
    ) {
        String payload = "{\"toolName\":\"" + escapeJson(toolName) + "\",\"args\":"
                + (sanitizedRequestJson == null ? "null" : sanitizedRequestJson) + "}";
        AiAgentStep step = checkpointService.startStep(
                runId, companyId, AgentStepType.TOOL_CALL, payload);
        return step.getId();
    }

    @Override
    public void finishToolStep(
            UUID runId,
            UUID stepId,
            long companyId,
            String toolName,
            AiToolExecution.ExecutionStatus status,
            String responseJson,
            String errorMessage,
            int latencyMs
    ) {
        stateMachine.incrementToolCallCount(runId, companyId);
        if (status == AiToolExecution.ExecutionStatus.SUCCESS) {
            String output = "{\"toolName\":\"" + escapeJson(toolName) + "\",\"status\":\"SUCCESS\",\"result\":"
                    + (responseJson == null ? "null" : responseJson) + "}";
            checkpointService.completeStep(stepId, companyId, output, latencyMs);
        } else {
            checkpointService.failStep(
                    stepId,
                    companyId,
                    toolName + " -> " + status + (errorMessage == null ? "" : ": " + errorMessage),
                    latencyMs
            );
        }
    }

    private static String escapeJson(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
