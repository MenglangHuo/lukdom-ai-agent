package com.bronx.ai.agent.service;

import com.bronx.ai.agent.config.AgentProperties;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.observability.dto.CorrelationContext;
import com.bronx.ai.observability.context.CorrelationContextHolder;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Recovers interrupted agent runs safely by validating recoverability invariants and
 * resuming execution from recorded {@code ai_agent_steps} checkpoints under run lock fencing.
 */
@Service
public class AgentRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(AgentRecoveryService.class);
    private static final List<AgentRunState> RECOVERABLE_STATES = List.of(
            AgentRunState.PLANNING,
            AgentRunState.EXECUTING,
            AgentRunState.VERIFYING
    );

    private final AgentStateMachine stateMachine;
    private final AiAgentRunRepository runRepository;
    private final AgentOrchestrator orchestrator;
    private final AgentProperties agentProperties;

    public AgentRecoveryService(
            AgentStateMachine stateMachine,
            AiAgentRunRepository runRepository,
            AgentOrchestrator orchestrator,
            AgentProperties agentProperties
    ) {
        this.stateMachine = stateMachine;
        this.runRepository = runRepository;
        this.orchestrator = orchestrator;
        this.agentProperties = agentProperties;
    }

    public AiAgentRun resumeRun(UUID runId, long companyId) {
        AiAgentRun run = stateMachine.getRunForCompany(runId, companyId);
        if (!run.getState().isRecoverable() && run.getState() != AgentRunState.NEW) {
            throw new InvalidStateTransitionException(
                    "Agent run " + runId + " is in state " + run.getState() + " and cannot be resumed");
        }
        if (stateMachine.isStandaloneToolRunPayload(run.getRequestPayload())) {
            stateMachine.markFailedSafely(
                    runId, companyId, "Standalone tool execution interrupted before completion");
            return stateMachine.getRunForCompany(runId, companyId);
        }
        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("runId", runId)
                .addKeyValue("fromState", run.getState())
                .log("Resuming interrupted agent run from latest checkpoint");
        return orchestrator.resumeRun(run);
    }

    public List<AiAgentRun> recoverStaleRunsForCompany(long companyId) {
        Instant cutoff = Instant.now().minusSeconds(agentProperties.recoveryStaleSeconds());
        List<AiAgentRun> staleRuns = runRepository.findStaleRecoverableRuns(
                companyId, RECOVERABLE_STATES, cutoff);
        List<AiAgentRun> recovered = new ArrayList<>();
        for (AiAgentRun staleRun : staleRuns) {
            tryRecoverScheduledRun(staleRun).ifPresent(recovered::add);
        }
        return recovered;
    }

    public int recoverStaleRunsBatch(int batchSize) {
        Instant cutoff = Instant.now().minusSeconds(agentProperties.recoveryStaleSeconds());
        List<AiAgentRun> candidates = runRepository.findStaleRecoverableRunsBefore(
                RECOVERABLE_STATES, cutoff, PageRequest.of(0, Math.max(1, batchSize)));
        int recoveredCount = 0;
        for (AiAgentRun candidate : candidates) {
            if (tryRecoverScheduledRun(candidate).isPresent()) {
                recoveredCount++;
            }
        }
        if (recoveredCount > 0) {
            log.atInfo()
                    .addKeyValue("recoveredCount", recoveredCount)
                    .log("Recovered stale interrupted agent runs");
        }
        return recoveredCount;
    }

    private Optional<AiAgentRun> tryRecoverScheduledRun(AiAgentRun run) {
        if (stateMachine.isStandaloneToolRunPayload(run.getRequestPayload())) {
            stateMachine.markFailedSafely(
                    run.getId(),
                    run.getCompanyId(),
                    "Standalone tool execution interrupted before completion");
            log.atWarn()
                    .addKeyValue("companyId", run.getCompanyId())
                    .addKeyValue("runId", run.getId())
                    .log("Marked stale standalone tool execution run as FAILED");
            return Optional.empty();
        }
        boolean boundTenantHere = !TenantContextHolder.isPresent();
        CorrelationContext prevCorrelation = CorrelationContextHolder.bindRun(
                run.getCompanyId(), run.getUserId(), run.getId(), run.getConversationId());
        if (boundTenantHere) {
            TenantContextHolder.set(new TenantContext(
                    run.getCompanyId(), run.getUserId(), null, Set.of()));
        }
        try {
            return Optional.of(orchestrator.resumeRun(run));
        } catch (ConcurrentCoordinationException lockConflict) {
            log.atDebug()
                    .addKeyValue("companyId", run.getCompanyId())
                    .addKeyValue("runId", run.getId())
                    .log("Skipping stale run already locked by active worker");
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.atWarn()
                    .addKeyValue("companyId", run.getCompanyId())
                    .addKeyValue("runId", run.getId())
                    .addKeyValue("error", ex.getMessage())
                    .log("Stale run recovery attempt did not complete");
            return Optional.empty();
        } finally {
            if (boundTenantHere) {
                TenantContextHolder.clear();
            }
            CorrelationContextHolder.restore(prevCorrelation);
        }
    }
}
