package com.bronx.ai.agent.service;

import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentStepStatus;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.repository.AiAgentStepRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages monotonic write-ahead step checkpoints in {@code ai_agent_steps}
 * using short transactions so slow LLM/CRM network I/O never holds DB locks.
 */
@Service
public class StepCheckpointService {

    private final AiAgentStepRepository stepRepository;
    private final TransactionTemplate transactionTemplate;

    public StepCheckpointService(
            AiAgentStepRepository stepRepository,
            TransactionTemplate transactionTemplate
    ) {
        this.stepRepository = stepRepository;
        this.transactionTemplate = transactionTemplate;
    }

    public AiAgentStep startStep(
            UUID runId,
            long companyId,
            AgentStepType stepType,
            String inputPayloadJson
    ) {
        AiAgentStep saved = transactionTemplate.execute(tx -> {
            int nextStepNumber = stepRepository.findMaxStepNumber(companyId, runId) + 1;
            AiAgentStep step = new AiAgentStep(
                    companyId,
                    runId,
                    nextStepNumber,
                    stepType,
                    AgentStepStatus.STARTED,
                    inputPayloadJson
            );
            return stepRepository.saveAndFlush(step);
        });
        if (saved == null) {
            throw new IllegalStateException("Failed to start checkpoint step " + stepType + " for run " + runId);
        }
        return saved;
    }

    public void completeStep(
            UUID stepId,
            long companyId,
            String outputPayloadJson,
            int latencyMs
    ) {
        transactionTemplate.executeWithoutResult(tx ->
                stepRepository.findByIdAndCompanyId(stepId, companyId).ifPresent(step -> {
                    step.setStatus(AgentStepStatus.COMPLETED);
                    step.setOutputPayload(outputPayloadJson);
                    step.setLatencyMs(latencyMs);
                    stepRepository.save(step);
                })
        );
    }

    public void failStep(
            UUID stepId,
            long companyId,
            String errorMessage,
            int latencyMs
    ) {
        transactionTemplate.executeWithoutResult(tx ->
                stepRepository.findByIdAndCompanyId(stepId, companyId).ifPresent(step -> {
                    step.setStatus(AgentStepStatus.FAILED);
                    step.setErrorMessage(errorMessage);
                    step.setLatencyMs(latencyMs);
                    stepRepository.save(step);
                })
        );
    }

    public void skipStep(
            UUID stepId,
            long companyId,
            String note,
            int latencyMs
    ) {
        transactionTemplate.executeWithoutResult(tx ->
                stepRepository.findByIdAndCompanyId(stepId, companyId).ifPresent(step -> {
                    step.setStatus(AgentStepStatus.SKIPPED);
                    step.setErrorMessage(note);
                    step.setLatencyMs(latencyMs);
                    stepRepository.save(step);
                })
        );
    }

    /**
     * Persists a checkpoint row directly in {@link AgentStepStatus#FAILED} state in a single
     * insert when a step is blocked before execution starts.
     */
    public AiAgentStep recordFailedStep(
            UUID runId,
            long companyId,
            AgentStepType stepType,
            String inputPayloadJson,
            String errorMessage,
            int latencyMs
    ) {
        AiAgentStep saved = transactionTemplate.execute(tx -> {
            int nextStepNumber = stepRepository.findMaxStepNumber(companyId, runId) + 1;
            AiAgentStep step = new AiAgentStep(
                    companyId,
                    runId,
                    nextStepNumber,
                    stepType,
                    AgentStepStatus.FAILED,
                    inputPayloadJson
            );
            step.setErrorMessage(errorMessage);
            step.setLatencyMs(latencyMs);
            return stepRepository.saveAndFlush(step);
        });
        if (saved == null) {
            throw new IllegalStateException("Failed to record failed checkpoint step " + stepType + " for run " + runId);
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public Optional<AiAgentStep> findCompletedStep(
            UUID runId,
            long companyId,
            AgentStepType stepType
    ) {
        return stepRepository.findFirstByCompanyIdAndRunIdAndStepTypeAndStatusOrderByStepNumberAsc(
                companyId, runId, stepType, AgentStepStatus.COMPLETED);
    }

    @Transactional(readOnly = true)
    public List<AiAgentStep> listStepsForRun(UUID runId, long companyId) {
        return stepRepository.findByCompanyIdAndRunIdOrderByStepNumberAsc(companyId, runId);
    }
}
