package com.bronx.ai.agent.orchestrator;

import com.bronx.ai.agent.domain.AgentRunState;
import com.bronx.ai.agent.domain.AiAgentRun;
import com.bronx.ai.agent.domain.AiAgentRunRepository;
import com.bronx.ai.agent.state.AgentStateMachine;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Recovers interrupted agent runs safely by validating recoverability invariants and
 * resuming execution from recorded {@code ai_agent_steps} checkpoints.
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
        return staleRuns.stream()
                .map(orchestrator::resumeRun)
                .toList();
    }
}
