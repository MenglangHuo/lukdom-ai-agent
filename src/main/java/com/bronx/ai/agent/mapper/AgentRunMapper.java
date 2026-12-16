package com.bronx.ai.agent.mapper;

import com.bronx.ai.agent.dto.AgentRunEventDto;
import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.AgentStepDto;
import com.bronx.ai.agent.dto.RunResponseSnapshot;
import com.bronx.ai.agent.dto.SubmitAgentRunCommand;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.service.StepCheckpointService;
import com.bronx.ai.security.dto.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maps agent runs, steps, commands, SSE terminal events, and JSONB checkpoint payloads.
 */
@Component
public class AgentRunMapper {

    private final StepCheckpointService checkpointService;
    private final JsonMapper jsonMapper;

    public AgentRunMapper(StepCheckpointService checkpointService, JsonMapper jsonMapper) {
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public SubmitAgentRunCommand toSubmitCommand(
            TenantContext tenant,
            SubmitAgentRunRequest request,
            String effectiveKey
    ) {
        return new SubmitAgentRunCommand(
                tenant.companyId(),
                tenant.userId(),
                request.conversationId(),
                Boolean.TRUE.equals(request.createConversation()),
                effectiveKey,
                request.query(),
                request.includeRag(),
                request.topK(),
                Boolean.TRUE.equals(request.confirmScopeChange()),
                request.uiContext());
    }

    public AgentRunResponse toResponse(AiAgentRun run, boolean replayed, boolean includeSteps) {
        RunResponseSnapshot payload = parseResponsePayload(run.getResponsePayload());
        List<AgentStepDto> steps = includeSteps
                ? checkpointService.listStepsForRun(run.getId(), run.getCompanyId()).stream()
                        .map(AgentStepDto::from)
                        .toList()
                : List.of();

        return new AgentRunResponse(
                run.getId(),
                run.getCompanyId(),
                run.getConversationId(),
                run.getState(),
                run.getIntent(),
                run.getVerificationStatus(),
                run.getIterationCount(),
                run.getToolCallCount(),
                run.getIdempotencyKey(),
                replayed,
                payload != null ? payload.pendingApprovalId() : null,
                payload != null ? payload.answer() : null,
                payload != null ? payload.provider() : null,
                payload != null ? payload.model() : null,
                payload != null && payload.citations() != null ? payload.citations() : List.of(),
                payload != null && payload.injectionWarnings() != null ? payload.injectionWarnings() : List.of(),
                payload != null && payload.toolExecutionIds() != null ? payload.toolExecutionIds() : List.of(),
                payload != null ? payload.verificationNote() : null,
                run.getErrorMessage(),
                run.getStartedAt(),
                run.getCompletedAt(),
                run.getCreatedAt(),
                steps,
                run.getTraceId(),
                payload != null && payload.entityReferences() != null ? payload.entityReferences() : List.of()
        );
    }

    public AgentRunEventDto toTerminalEvent(AgentRunResponse response) {
        String eventType = switch (response.state()) {
            case WAITING_APPROVAL -> "approval.required";
            case FAILED -> "run.failed";
            default -> "run.completed";
        };
        String message = switch (response.state()) {
            case WAITING_APPROVAL -> "Human approval required before executing CRM mutation";
            case FAILED -> response.errorMessage() != null ? response.errorMessage() : "Agent run failed";
            default -> response.verificationNote() != null ? response.verificationNote() : "Agent run completed";
        };
        return new AgentRunEventDto(
                response.id(),
                response.companyId(),
                eventType,
                response.state(),
                null,
                message,
                response.pendingApprovalId(),
                response,
                Instant.now());
    }

    public String resolveIdempotencyKey(String bodyKey, String headerKey) {
        if (headerKey != null && !headerKey.isBlank()) {
            return headerKey.strip();
        }
        if (bodyKey != null && !bodyKey.isBlank()) {
            return bodyKey.strip();
        }
        return null;
    }

    public String toJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize agent payload", ex);
        }
    }

    public <T> T fromJson(String json, Class<T> type) {
        try {
            return jsonMapper.readValue(json, type);
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Failed to deserialize checkpoint payload as " + type.getSimpleName(), ex);
        }
    }

    private RunResponseSnapshot parseResponsePayload(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(json, RunResponseSnapshot.class);
        } catch (Exception ex) {
            return null;
        }
    }
}
