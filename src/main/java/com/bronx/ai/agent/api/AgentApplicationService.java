package com.bronx.ai.agent.api;

import com.bronx.ai.agent.api.dto.AgentRunResponse;
import com.bronx.ai.agent.api.dto.AgentStepDto;
import com.bronx.ai.agent.api.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.domain.AiAgentRun;
import com.bronx.ai.agent.domain.AiAgentRunRepository;
import com.bronx.ai.agent.orchestrator.AgentOrchestrator;
import com.bronx.ai.agent.orchestrator.AgentRecoveryService;
import com.bronx.ai.agent.state.AgentStateMachine;
import com.bronx.ai.agent.state.StepCheckpointService;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

/**
 * Application orchestration service backing {@link AgentController}.
 * Resolves tenant identity, normalizes idempotency keys, delegates lifecycle execution/recovery,
 * and maps persistent entities to API response DTOs.
 */
@Service
public class AgentApplicationService {

    private final AgentOrchestrator orchestrator;
    private final AgentRecoveryService recoveryService;
    private final AgentStateMachine stateMachine;
    private final StepCheckpointService checkpointService;
    private final AiAgentRunRepository runRepository;
    private final JsonMapper jsonMapper;

    public AgentApplicationService(
            AgentOrchestrator orchestrator,
            AgentRecoveryService recoveryService,
            AgentStateMachine stateMachine,
            StepCheckpointService checkpointService,
            AiAgentRunRepository runRepository,
            JsonMapper jsonMapper
    ) {
        this.orchestrator = orchestrator;
        this.recoveryService = recoveryService;
        this.stateMachine = stateMachine;
        this.checkpointService = checkpointService;
        this.runRepository = runRepository;
        this.jsonMapper = jsonMapper;
    }

    public AgentRunResponse submitRun(SubmitAgentRunRequest request, String headerIdempotencyKey) {
        TenantContext tenant = TenantContextHolder.get();
        String effectiveKey = resolveIdempotencyKey(request.idempotencyKey(), headerIdempotencyKey);

        AgentOrchestrator.OrchestrationResult result = orchestrator.submitAndExecute(
                new AgentOrchestrator.SubmitCommand(
                        tenant.companyId(),
                        tenant.userId(),
                        request.conversationId(),
                        Boolean.TRUE.equals(request.createConversation()),
                        effectiveKey,
                        request.query(),
                        request.includeRag(),
                        request.topK(),
                        Boolean.TRUE.equals(request.confirmScopeChange())
                )
        );
        return toResponse(result.run(), result.replayedFromIdempotency(), true);
    }

    @Transactional(readOnly = true)
    public Page<AgentRunResponse> listRuns(Pageable pageable) {
        long companyId = TenantContextHolder.get().companyId();
        return runRepository.findByCompanyIdOrderByCreatedAtDesc(companyId, pageable)
                .map(run -> toResponse(run, false, false));
    }

    @Transactional(readOnly = true)
    public AgentRunResponse getRun(UUID runId) {
        long companyId = TenantContextHolder.get().companyId();
        AiAgentRun run = stateMachine.getRunForCompany(runId, companyId);
        return toResponse(run, false, true);
    }

    public AgentRunResponse resumeRun(UUID runId) {
        long companyId = TenantContextHolder.get().companyId();
        AiAgentRun resumed = recoveryService.resumeRun(runId, companyId);
        return toResponse(resumed, false, true);
    }

    private AgentRunResponse toResponse(AiAgentRun run, boolean replayed, boolean includeSteps) {
        AgentOrchestrator.RunResponseSnapshot payload = parseResponsePayload(run.getResponsePayload());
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
                payload != null ? payload.citations() : List.of(),
                payload != null ? payload.injectionWarnings() : List.of(),
                payload != null ? payload.toolExecutionIds() : List.of(),
                payload != null ? payload.verificationNote() : null,
                run.getErrorMessage(),
                run.getStartedAt(),
                run.getCompletedAt(),
                run.getCreatedAt(),
                steps,
                run.getTraceId()
        );
    }

    private AgentOrchestrator.RunResponseSnapshot parseResponsePayload(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(json, AgentOrchestrator.RunResponseSnapshot.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String resolveIdempotencyKey(String bodyKey, String headerKey) {
        if (headerKey != null && !headerKey.isBlank()) {
            return headerKey.strip();
        }
        if (bodyKey != null && !bodyKey.isBlank()) {
            return bodyKey.strip();
        }
        return null;
    }
}
