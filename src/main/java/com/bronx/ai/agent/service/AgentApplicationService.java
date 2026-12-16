package com.bronx.ai.agent.service;

import com.bronx.ai.agent.config.AgentProperties;
import com.bronx.ai.agent.dto.AgentOrchestrationResult;
import com.bronx.ai.agent.dto.AgentRunEventDto;
import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.SubmitAgentRunCommand;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.mapper.AgentRunMapper;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import com.bronx.ai.observability.dto.CorrelationContext;
import com.bronx.ai.observability.context.CorrelationContextHolder;
import com.bronx.ai.security.context.CallerTokenHolder;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Application orchestration service backing {@code AgentController}.
 * Resolves tenant identity, delegates lifecycle execution/recovery, streams SSE progress events,
 * and maps runs via {@link AgentRunMapper}.
 */
@Service
public class AgentApplicationService {

    private final AgentOrchestrator orchestrator;
    private final AgentRecoveryService recoveryService;
    private final AgentStateMachine stateMachine;
    private final AiAgentRunRepository runRepository;
    private final AgentRunMapper runMapper;
    private final AgentProperties agentProperties;
    private final AgentRunStreamBroker streamBroker;

    public AgentApplicationService(
            AgentOrchestrator orchestrator,
            AgentRecoveryService recoveryService,
            AgentStateMachine stateMachine,
            AiAgentRunRepository runRepository,
            AgentRunMapper runMapper,
            AgentProperties agentProperties,
            AgentRunStreamBroker streamBroker
    ) {
        this.orchestrator = Objects.requireNonNull(orchestrator, "orchestrator");
        this.recoveryService = Objects.requireNonNull(recoveryService, "recoveryService");
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.runRepository = Objects.requireNonNull(runRepository, "runRepository");
        this.runMapper = Objects.requireNonNull(runMapper, "runMapper");
        this.agentProperties = Objects.requireNonNull(agentProperties, "agentProperties");
        this.streamBroker = Objects.requireNonNull(streamBroker, "streamBroker");
    }

    public AgentRunResponse submitRun(SubmitAgentRunRequest request, String headerIdempotencyKey) {
        TenantContext tenant = TenantContextHolder.get();
        String effectiveKey = runMapper.resolveIdempotencyKey(request.idempotencyKey(), headerIdempotencyKey);

        AgentOrchestrationResult result = orchestrator.submitAndExecute(
                runMapper.toSubmitCommand(tenant, request, effectiveKey));
        AgentRunResponse response = runMapper.toResponse(
                result.run(), result.replayedFromIdempotency(), true);
        publishTerminalEvent(response);
        return response;
    }

    public SseEmitter streamRun(SubmitAgentRunRequest request, String headerIdempotencyKey) {
        TenantContext tenant = TenantContextHolder.get();
        String callerToken = CallerTokenHolder.getOrNull();
        CorrelationContext correlation = CorrelationContextHolder.getOrNull();
        String effectiveKey = runMapper.resolveIdempotencyKey(request.idempotencyKey(), headerIdempotencyKey);

        SseEmitter emitter = new SseEmitter(agentProperties.streamTimeoutMs());
        SubmitAgentRunCommand command = runMapper.toSubmitCommand(tenant, request, effectiveKey);

        Thread.startVirtualThread(() -> {
            CorrelationContextHolder.set(correlation);
            TenantContextHolder.set(tenant);
            if (callerToken != null) {
                CallerTokenHolder.set(callerToken);
            }
            try {
                AgentOrchestrationResult result = orchestrator.submitAndExecute(
                        command, event -> AgentRunStreamBroker.sendToEmitter(emitter, event));
                AgentRunResponse response = runMapper.toResponse(
                        result.run(), result.replayedFromIdempotency(), true);
                AgentRunEventDto terminalEvent = runMapper.toTerminalEvent(response);
                AgentRunStreamBroker.sendToEmitter(emitter, terminalEvent);
                streamBroker.publish(terminalEvent);
            } catch (RuntimeException ex) {
                AgentRunEventDto errorEvent = new AgentRunEventDto(
                        null,
                        tenant.companyId(),
                        "run.failed",
                        AgentRunState.FAILED,
                        null,
                        ex.getMessage() != null ? ex.getMessage() : "Agent run execution failed",
                        null,
                        null,
                        Instant.now());
                AgentRunStreamBroker.sendToEmitter(emitter, errorEvent);
            } finally {
                CallerTokenHolder.clear();
                TenantContextHolder.clear();
                CorrelationContextHolder.clear();
            }
        });

        return emitter;
    }

    @Transactional(readOnly = true)
    public SseEmitter subscribeRunEvents(UUID runId) {
        long companyId = TenantContextHolder.get().companyId();
        AiAgentRun run = stateMachine.getRunForCompany(runId, companyId);
        if (run.getState().isTerminal() || run.getState() == AgentRunState.WAITING_APPROVAL) {
            SseEmitter immediateEmitter = new SseEmitter(agentProperties.streamTimeoutMs());
            AgentRunResponse response = runMapper.toResponse(run, false, true);
            AgentRunStreamBroker.sendToEmitter(immediateEmitter, runMapper.toTerminalEvent(response));
            return immediateEmitter;
        }
        SseEmitter emitter = streamBroker.register(companyId, runId, agentProperties.streamTimeoutMs());
        AgentRunStreamBroker.sendToEmitter(
                emitter,
                new AgentRunEventDto(
                        run.getId(),
                        companyId,
                        "run.subscribed",
                        run.getState(),
                        null,
                        "Subscribed to live run events",
                        null,
                        null,
                        Instant.now()));
        return emitter;
    }

    @Transactional(readOnly = true)
    public Page<AgentRunResponse> listRuns(Pageable pageable) {
        long companyId = TenantContextHolder.get().companyId();
        return runRepository.findByCompanyIdOrderByCreatedAtDesc(companyId, pageable)
                .map(run -> runMapper.toResponse(run, false, false));
    }

    @Transactional(readOnly = true)
    public AgentRunResponse getRun(UUID runId) {
        long companyId = TenantContextHolder.get().companyId();
        AiAgentRun run = stateMachine.getRunForCompany(runId, companyId);
        return runMapper.toResponse(run, false, true);
    }

    public AgentRunResponse resumeRun(UUID runId) {
        long companyId = TenantContextHolder.get().companyId();
        AiAgentRun resumed = recoveryService.resumeRun(runId, companyId);
        AgentRunResponse response = runMapper.toResponse(resumed, false, true);
        publishTerminalEvent(response);
        return response;
    }

    private void publishTerminalEvent(AgentRunResponse response) {
        if (response != null) {
            streamBroker.publish(runMapper.toTerminalEvent(response));
        }
    }
}
