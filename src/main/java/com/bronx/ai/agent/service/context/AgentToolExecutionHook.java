package com.bronx.ai.agent.service.context;

import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.service.AgentStateMachine;
import com.bronx.ai.agent.service.StepCheckpointService;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.service.ToolExecutionHook;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Bridges {@code com.bronx.ai.tools.service.ToolExecutionService} to {@link AiAgentRun}
 * and {@code ai_agent_steps} without introducing a dependency from {@code tools} onto {@code agent}.
 */
@Component
public class AgentToolExecutionHook implements ToolExecutionHook {

    private final StepCheckpointService checkpointService;
    private final AgentStateMachine stateMachine;
    private final JsonMapper jsonMapper;

    public AgentToolExecutionHook(
            StepCheckpointService checkpointService,
            AgentStateMachine stateMachine,
            JsonMapper jsonMapper
    ) {
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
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
        String payload = buildToolInputJson(toolName, sanitizedRequestJson);
        AiAgentStep step = checkpointService.startStep(
                runId, companyId, AgentStepType.TOOL_CALL, payload);
        return step.getId();
    }

    @Override
    public UUID recordFailedToolStep(
            UUID runId,
            long companyId,
            String toolName,
            String sanitizedRequestJson,
            String errorMessage
    ) {
        stateMachine.incrementToolCallCount(runId, companyId);
        String payload = buildToolInputJson(toolName, sanitizedRequestJson);
        AiAgentStep step = checkpointService.recordFailedStep(
                runId,
                companyId,
                AgentStepType.TOOL_CALL,
                payload,
                toolName + " -> DENIED" + (errorMessage == null ? "" : ": " + errorMessage),
                0);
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
            checkpointService.completeStep(
                    stepId, companyId, buildToolOutputJson(toolName, responseJson), latencyMs);
        } else {
            checkpointService.failStep(
                    stepId,
                    companyId,
                    toolName + " -> " + status + (errorMessage == null ? "" : ": " + errorMessage),
                    latencyMs
            );
        }
    }

    @Override
    public UUID startStandaloneRun(
            long companyId,
            long userId,
            String toolName,
            String sanitizedRequestJson
    ) {
        return stateMachine.startStandaloneToolRun(companyId, userId, toolName, sanitizedRequestJson);
    }

    @Override
    public void finishStandaloneRun(
            UUID runId,
            long companyId,
            AiToolExecution.ExecutionStatus status,
            String responseJson,
            String errorMessage
    ) {
        boolean succeeded = status == AiToolExecution.ExecutionStatus.SUCCESS;
        stateMachine.finishStandaloneToolRun(runId, companyId, succeeded, responseJson, errorMessage);
    }

    @Override
    public UUID recordTerminalStandaloneRun(
            long companyId,
            long userId,
            String toolName,
            String sanitizedRequestJson,
            String errorMessage
    ) {
        return stateMachine.recordTerminalStandaloneToolRun(
                companyId, userId, toolName, sanitizedRequestJson, errorMessage);
    }

    private String buildToolInputJson(String toolName, String sanitizedRequestJson) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("toolName", toolName == null ? "" : toolName);
        setJsonOrText(node, "args", sanitizedRequestJson);
        return serializeNode(node);
    }

    private String buildToolOutputJson(String toolName, String responseJson) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("toolName", toolName == null ? "" : toolName);
        node.put("status", "SUCCESS");
        setJsonOrText(node, "result", responseJson);
        return serializeNode(node);
    }

    private void setJsonOrText(ObjectNode node, String field, String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            node.putNull(field);
            return;
        }
        try {
            node.set(field, jsonMapper.readTree(rawJson));
        } catch (Exception ex) {
            node.put(field, rawJson);
        }
    }

    private String serializeNode(ObjectNode node) {
        try {
            return jsonMapper.writeValueAsString(node);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
