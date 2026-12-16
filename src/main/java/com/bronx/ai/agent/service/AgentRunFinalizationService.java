package com.bronx.ai.agent.service;

import com.bronx.ai.agent.dto.AgentPlan;
import com.bronx.ai.agent.dto.ContextCheckpointSnapshot;
import com.bronx.ai.agent.dto.EntityReferenceDto;
import com.bronx.ai.agent.dto.RunRequestSnapshot;
import com.bronx.ai.agent.dto.RunResponseSnapshot;
import com.bronx.ai.agent.dto.SynthesisCheckpointSnapshot;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.agent.mapper.AgentRunMapper;
import com.bronx.ai.agent.service.verification.StructuredOutputValidator;
import com.bronx.ai.agent.service.verification.VerificationService;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.conversation.service.ConversationService;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import com.bronx.ai.tools.service.ApprovalExecutionHook.ApprovalRequiredException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Handles terminal and pause transitions for agent runs: post-write CRM verification,
 * structured output validation/sanitization, entity reference extraction, HITL approval
 * escalation ({@code WAITING_APPROVAL}), and loop-guard termination ({@code FAILED}).
 */
@Service
public class AgentRunFinalizationService {

    private final AgentStateMachine stateMachine;
    private final StepCheckpointService checkpointService;
    private final AiToolExecutionRepository toolExecutionRepository;
    private final VerificationService verificationService;
    private final StructuredOutputValidator structuredOutputValidator;
    private final EntityReferenceExtractor entityReferenceExtractor;
    private final ConversationService conversationService;
    private final AuditLogService auditLogService;
    private final AgentRunMapper runMapper;
    private final AgentRunStreamBroker streamBroker;

    public AgentRunFinalizationService(
            AgentStateMachine stateMachine,
            StepCheckpointService checkpointService,
            AiToolExecutionRepository toolExecutionRepository,
            VerificationService verificationService,
            StructuredOutputValidator structuredOutputValidator,
            EntityReferenceExtractor entityReferenceExtractor,
            ConversationService conversationService,
            AuditLogService auditLogService,
            AgentRunMapper runMapper,
            AgentRunStreamBroker streamBroker
    ) {
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.toolExecutionRepository = Objects.requireNonNull(toolExecutionRepository, "toolExecutionRepository");
        this.verificationService = Objects.requireNonNull(verificationService, "verificationService");
        this.structuredOutputValidator = Objects.requireNonNull(structuredOutputValidator, "structuredOutputValidator");
        this.entityReferenceExtractor = Objects.requireNonNull(entityReferenceExtractor, "entityReferenceExtractor");
        this.conversationService = Objects.requireNonNull(conversationService, "conversationService");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
        this.runMapper = Objects.requireNonNull(runMapper, "runMapper");
        this.streamBroker = Objects.requireNonNull(streamBroker, "streamBroker");
    }

    public AiAgentRun verifyAndCompleteRun(
            UUID runId,
            long companyId,
            long userId,
            UUID conversationId,
            RunRequestSnapshot requestSnapshot,
            ContextCheckpointSnapshot contextSnapshot,
            SynthesisCheckpointSnapshot synthesisSnapshot,
            AgentPlan plan
    ) {
        long startNanos = System.nanoTime();
        AiAgentStep verifyStep = checkpointService.startStep(
                runId, companyId, AgentStepType.VERIFICATION_CHECK, "{}");

        List<AiToolExecution> toolExecutions = toolExecutionRepository
                .findByCompanyIdAndRunIdOrderByCreatedAtAsc(companyId, runId);

        VerificationService.RunVerificationSummary verificationSummary =
                verificationService.verifyRunWrites(companyId, runId, toolExecutions);

        String clientIp = TenantContextHolder.isPresent() ? TenantContextHolder.get().clientIp() : null;

        if (!verificationSummary.allVerified()) {
            String message = verificationSummary.failureReason() != null
                    ? verificationSummary.failureReason()
                    : "One or more CRM write tool verifications failed";
            auditLogService.recordEvent(
                    companyId,
                    userId,
                    runId,
                    "WRITE_VERIFICATION_RESULT",
                    "agent_run",
                    runId.toString(),
                    AuditOutcome.FAILED,
                    clientIp,
                    Map.of("reason", message));
            checkpointService.failStep(verifyStep.getId(), companyId, message, elapsedMs(startNanos));
            return stateMachine.transition(
                    runId,
                    companyId,
                    AgentRunState.FAILED,
                    null,
                    AgentVerificationStatus.FAILED,
                    null,
                    message
            );
        }

        String formattedAnswer = structuredOutputValidator.formatFinalAnswer(
                synthesisSnapshot.answer(), contextSnapshot.citations());
        StructuredOutputValidator.ValidationResult outputCheck =
                structuredOutputValidator.validateAnswer(formattedAnswer);
        if (!outputCheck.valid()) {
            String message = outputCheck.reason();
            checkpointService.failStep(verifyStep.getId(), companyId, message, elapsedMs(startNanos));
            return stateMachine.transition(
                    runId,
                    companyId,
                    AgentRunState.FAILED,
                    null,
                    AgentVerificationStatus.FAILED,
                    null,
                    message
            );
        }

        AgentVerificationStatus verificationStatus = verificationSummary.runStatus();
        boolean hasWriteTools = verificationStatus == AgentVerificationStatus.VERIFIED;
        if (hasWriteTools) {
            auditLogService.recordEvent(
                    companyId,
                    userId,
                    runId,
                    "WRITE_VERIFICATION_RESULT",
                    "agent_run",
                    runId.toString(),
                    AuditOutcome.SUCCESS,
                    clientIp,
                    Map.of("verifiedOutcomeCount", verificationSummary.outcomes().size()));
        }

        String verificationNote = resolveVerificationNote(plan, hasWriteTools);
        List<UUID> executionIds = toolExecutions.stream().map(AiToolExecution::getId).toList();
        List<EntityReferenceDto> entityReferences =
                entityReferenceExtractor.extract(toolExecutions, formattedAnswer);

        RunResponseSnapshot finalResponse = new RunResponseSnapshot(
                formattedAnswer,
                synthesisSnapshot.provider(),
                synthesisSnapshot.model(),
                contextSnapshot.citations(),
                contextSnapshot.injectionWarnings(),
                executionIds,
                synthesisSnapshot.promptTokens(),
                synthesisSnapshot.completionTokens(),
                verificationNote,
                null,
                entityReferences
        );

        String verifyOutput = runMapper.toJson(new VerificationOutput(
                verificationStatus, executionIds.size(), hasWriteTools, verificationNote));
        checkpointService.completeStep(verifyStep.getId(), companyId, verifyOutput, elapsedMs(startNanos));

        AiAgentRun completed = stateMachine.transition(
                runId,
                companyId,
                AgentRunState.COMPLETED,
                null,
                verificationStatus,
                runMapper.toJson(finalResponse),
                null
        );

        if (conversationId != null) {
            conversationService.recordTurnExchange(
                    companyId,
                    userId,
                    conversationId,
                    runId,
                    requestSnapshot.query(),
                    formattedAnswer,
                    runMapper.toJson(contextSnapshot.citations()),
                    synthesisSnapshot.completionTokens()
            );
        }

        streamBroker.emitProgress(
                runId,
                companyId,
                "step.completed",
                AgentRunState.COMPLETED,
                AgentStepType.VERIFICATION_CHECK.name(),
                verificationNote,
                null);
        return completed;
    }

    public AiAgentRun handleApprovalEscalation(
            UUID runId,
            long companyId,
            ContextCheckpointSnapshot contextSnapshot,
            ApprovalRequiredException approvalEx
    ) {
        long startNanos = System.nanoTime();
        String stepInput = runMapper.toJson(new ApprovalEscalationPayload(
                approvalEx.getApprovalId(),
                approvalEx.getActionType(),
                approvalEx.getRiskLevel(),
                approvalEx.getExpiresAt() != null ? approvalEx.getExpiresAt().toString() : null,
                approvalEx.getMessage()));
        AiAgentStep approvalStep = checkpointService.startStep(
                runId, companyId, AgentStepType.APPROVAL_REQUEST, stepInput);
        checkpointService.completeStep(approvalStep.getId(), companyId, stepInput, elapsedMs(startNanos));

        RunResponseSnapshot waitingResponse = new RunResponseSnapshot(
                approvalEx.getMessage(),
                "hitl-approval",
                "escalation-gate",
                contextSnapshot != null ? contextSnapshot.citations() : List.of(),
                contextSnapshot != null ? contextSnapshot.injectionWarnings() : List.of(),
                List.of(),
                0,
                0,
                "Awaiting human approval (" + approvalEx.getApprovalId() + ")",
                approvalEx.getApprovalId());

        AiAgentRun waiting = stateMachine.transition(
                runId,
                companyId,
                AgentRunState.WAITING_APPROVAL,
                null,
                AgentVerificationStatus.PENDING,
                runMapper.toJson(waitingResponse),
                null);
        streamBroker.emitProgress(
                runId,
                companyId,
                "step.completed",
                AgentRunState.WAITING_APPROVAL,
                AgentStepType.APPROVAL_REQUEST.name(),
                approvalEx.getMessage(),
                approvalEx.getApprovalId());
        return waiting;
    }

    public AiAgentRun handleLoopGuardTermination(
            UUID runId,
            long companyId,
            long userId,
            LoopGuardException loopEx
    ) {
        String clientIp = TenantContextHolder.isPresent() ? TenantContextHolder.get().clientIp() : null;
        auditLogService.recordEvent(
                companyId,
                userId,
                runId,
                "LOOP_GUARD_TRIGGERED",
                "agent_run",
                runId.toString(),
                AuditOutcome.FAILED,
                clientIp,
                Map.of(
                        "stopReason", loopEx.getReason().name(),
                        "iterations", loopEx.getIterationsCompleted(),
                        "toolCalls", loopEx.getToolCallsCompleted(),
                        "tokensUsed", loopEx.getTokensUsed(),
                        "detail", loopEx.getMessage() != null ? loopEx.getMessage() : "Loop guard tripped"));

        boolean hasWriteExecutions = toolExecutionRepository
                .findByCompanyIdAndRunIdOrderByCreatedAtAsc(companyId, runId)
                .stream()
                .anyMatch(exec -> exec.getRiskLevel() != ToolRiskLevel.READ_ONLY);

        AgentVerificationStatus verificationStatus = hasWriteExecutions
                ? AgentVerificationStatus.FAILED
                : AgentVerificationStatus.NOT_REQUIRED;

        return stateMachine.transition(
                runId,
                companyId,
                AgentRunState.FAILED,
                null,
                verificationStatus,
                null,
                loopEx.getMessage()
        );
    }

    private static String resolveVerificationNote(AgentPlan plan, boolean hasWriteTools) {
        if (plan.confirmationRequired()) {
            return "Scope change confirmation required before mutating CRM data";
        }
        if (hasWriteTools) {
            return "All CRM write executions verified via read-after-write lookup";
        }
        return "Read-only / conversational run verified";
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private record VerificationOutput(
            AgentVerificationStatus verificationStatus,
            int toolExecutionCount,
            boolean writeToolsExecuted,
            String note
    ) {}

    private record ApprovalEscalationPayload(
            UUID approvalId,
            String actionType,
            String riskLevel,
            String expiresAt,
            String reason
    ) {}
}
