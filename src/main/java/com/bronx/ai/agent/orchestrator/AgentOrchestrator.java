package com.bronx.ai.agent.orchestrator;

import com.bronx.ai.agent.domain.AgentRunState;
import com.bronx.ai.agent.domain.AgentStepType;
import com.bronx.ai.agent.domain.AgentVerificationStatus;
import com.bronx.ai.agent.domain.AiAgentRun;
import com.bronx.ai.agent.domain.AiAgentStep;
import com.bronx.ai.agent.planner.AgentIntent;
import com.bronx.ai.agent.planner.AgentPlan;
import com.bronx.ai.agent.planner.AllowedToolPolicy;
import com.bronx.ai.agent.planner.IntentClassifier;
import com.bronx.ai.agent.planner.PlanValidator;
import com.bronx.ai.agent.state.AgentRunContext;
import com.bronx.ai.agent.state.AgentRunContextHolder;
import com.bronx.ai.agent.state.AgentStateMachine;
import com.bronx.ai.agent.state.StepCheckpointService;
import com.bronx.ai.agent.verification.StructuredOutputValidator;
import com.bronx.ai.agent.verification.VerificationService;
import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.context.ContextBuilder;
import com.bronx.ai.context.ContextPolicy;
import com.bronx.ai.conversation.domain.AiConversation;
import com.bronx.ai.conversation.domain.ConversationStatus;
import com.bronx.ai.conversation.service.ConversationService;
import com.bronx.ai.memory.service.MemoryService;
import com.bronx.ai.observability.CorrelationContext;
import com.bronx.ai.observability.CorrelationContextHolder;
import com.bronx.ai.observability.UsageTrackingService;
import com.bronx.ai.provider.ModelRoutingService;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.rag.retrieval.DocumentRetrievalService;
import com.bronx.ai.rag.retrieval.RetrievedChunk;
import com.bronx.ai.reliability.guard.ExecutionLoopGuard;
import com.bronx.ai.reliability.guard.LoopGuardContextHolder;
import com.bronx.ai.reliability.guard.LoopGuardException;
import com.bronx.ai.reliability.guard.ScopeContextHolder;
import com.bronx.ai.reliability.guard.ScopePolicyContext;
import com.bronx.ai.reliability.lock.DistributedLockService;
import com.bronx.ai.reliability.lock.TenantLockKey;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import com.bronx.ai.tools.ToolRegistry;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.audit.AiToolExecution;
import com.bronx.ai.tools.audit.AiToolExecutionRepository;
import com.bronx.ai.tools.audit.ApprovalExecutionHook.ApprovalRequiredException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Durable, checkpointed Spring AI orchestrator executing the lifecycle:
 * {@code NEW -> PLANNING -> EXECUTING -> VERIFYING -> COMPLETED | FAILED}
 * with Project 04 memory/history, Project 05 read-after-write verification,
 * Project 06 audit logging, Project 07 execution/token loop guards,
 * Project 08 scope drift controls, Project 09 HITL approvals, and Project 10
 * distributed lock fencing + trace correlation.
 */
@Service
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);

    private final AgentStateMachine stateMachine;
    private final StepCheckpointService checkpointService;
    private final DocumentRetrievalService retrievalService;
    private final ContextBuilder contextBuilder;
    private final ConversationService conversationService;
    private final MemoryService memoryService;
    private final ModelRoutingService modelRoutingService;
    private final ToolRegistry toolRegistry;
    private final IntentClassifier intentClassifier;
    private final AllowedToolPolicy allowedToolPolicy;
    private final PlanValidator planValidator;
    private final AiToolExecutionRepository toolExecutionRepository;
    private final VerificationService verificationService;
    private final StructuredOutputValidator structuredOutputValidator;
    private final AuditLogService auditLogService;
    private final ExecutionLoopGuard executionLoopGuard;
    private final UsageTrackingService usageTrackingService;
    private final RagProperties ragProperties;
    private final AgentProperties agentProperties;
    private final JsonMapper jsonMapper;
    private final DistributedLockService distributedLockService;

    public AgentOrchestrator(
            AgentStateMachine stateMachine,
            StepCheckpointService checkpointService,
            DocumentRetrievalService retrievalService,
            ContextBuilder contextBuilder,
            ConversationService conversationService,
            MemoryService memoryService,
            ModelRoutingService modelRoutingService,
            ToolRegistry toolRegistry,
            IntentClassifier intentClassifier,
            AllowedToolPolicy allowedToolPolicy,
            PlanValidator planValidator,
            AiToolExecutionRepository toolExecutionRepository,
            VerificationService verificationService,
            StructuredOutputValidator structuredOutputValidator,
            AuditLogService auditLogService,
            ExecutionLoopGuard executionLoopGuard,
            UsageTrackingService usageTrackingService,
            RagProperties ragProperties,
            AgentProperties agentProperties,
            JsonMapper jsonMapper
    ) {
        this(
                stateMachine,
                checkpointService,
                retrievalService,
                contextBuilder,
                conversationService,
                memoryService,
                modelRoutingService,
                toolRegistry,
                intentClassifier,
                allowedToolPolicy,
                planValidator,
                toolExecutionRepository,
                verificationService,
                structuredOutputValidator,
                auditLogService,
                executionLoopGuard,
                usageTrackingService,
                ragProperties,
                agentProperties,
                jsonMapper,
                null);
    }

    @Autowired
    public AgentOrchestrator(
            AgentStateMachine stateMachine,
            StepCheckpointService checkpointService,
            DocumentRetrievalService retrievalService,
            ContextBuilder contextBuilder,
            ConversationService conversationService,
            MemoryService memoryService,
            ModelRoutingService modelRoutingService,
            ToolRegistry toolRegistry,
            IntentClassifier intentClassifier,
            AllowedToolPolicy allowedToolPolicy,
            PlanValidator planValidator,
            AiToolExecutionRepository toolExecutionRepository,
            VerificationService verificationService,
            StructuredOutputValidator structuredOutputValidator,
            AuditLogService auditLogService,
            ExecutionLoopGuard executionLoopGuard,
            UsageTrackingService usageTrackingService,
            RagProperties ragProperties,
            AgentProperties agentProperties,
            JsonMapper jsonMapper,
            ObjectProvider<DistributedLockService> distributedLockServiceProvider
    ) {
        this.stateMachine = stateMachine;
        this.checkpointService = checkpointService;
        this.retrievalService = retrievalService;
        this.contextBuilder = contextBuilder;
        this.conversationService = conversationService;
        this.memoryService = memoryService;
        this.modelRoutingService = modelRoutingService;
        this.toolRegistry = toolRegistry;
        this.intentClassifier = intentClassifier;
        this.allowedToolPolicy = allowedToolPolicy;
        this.planValidator = planValidator;
        this.toolExecutionRepository = toolExecutionRepository;
        this.verificationService = verificationService;
        this.structuredOutputValidator = structuredOutputValidator;
        this.auditLogService = auditLogService;
        this.executionLoopGuard = executionLoopGuard;
        this.usageTrackingService = usageTrackingService;
        this.ragProperties = ragProperties;
        this.agentProperties = agentProperties;
        this.jsonMapper = jsonMapper;
        this.distributedLockService = distributedLockServiceProvider != null
                ? distributedLockServiceProvider.getIfAvailable()
                : null;
    }

    public record SubmitCommand(
            long companyId,
            long userId,
            UUID conversationId,
            boolean createConversation,
            String idempotencyKey,
            String query,
            Boolean includeRag,
            Integer topK,
            boolean confirmScopeChange
    ) {
        public SubmitCommand(
                long companyId,
                long userId,
                UUID conversationId,
                boolean createConversation,
                String idempotencyKey,
                String query,
                Boolean includeRag,
                Integer topK
        ) {
            this(companyId, userId, conversationId, createConversation, idempotencyKey, query, includeRag, topK, false);
        }
    }

    public record RunRequestSnapshot(
            String query,
            UUID conversationId,
            boolean includeRag,
            int ragTopK,
            String payloadHash,
            Boolean confirmScopeChange
    ) {
        public boolean isScopeChangeConfirmed() {
            return Boolean.TRUE.equals(confirmScopeChange);
        }
    }

    public record ContextCheckpointSnapshot(
            String systemPrompt,
            String userPrompt,
            List<ContextBuilder.Citation> citations,
            List<String> injectionWarnings,
            int retrievedChunkCount
    ) {}

    public record SynthesisCheckpointSnapshot(
            String answer,
            String provider,
            String model,
            Integer promptTokens,
            Integer completionTokens
    ) {}

    public record RunResponseSnapshot(
            String answer,
            String provider,
            String model,
            List<ContextBuilder.Citation> citations,
            List<String> injectionWarnings,
            List<UUID> toolExecutionIds,
            Integer promptTokens,
            Integer completionTokens,
            String verificationNote,
            UUID pendingApprovalId
    ) {
        public RunResponseSnapshot(
                String answer,
                String provider,
                String model,
                List<ContextBuilder.Citation> citations,
                List<String> injectionWarnings,
                List<UUID> toolExecutionIds,
                Integer promptTokens,
                Integer completionTokens,
                String verificationNote
        ) {
            this(
                    answer,
                    provider,
                    model,
                    citations,
                    injectionWarnings,
                    toolExecutionIds,
                    promptTokens,
                    completionTokens,
                    verificationNote,
                    null);
        }
    }

    public record OrchestrationResult(AiAgentRun run, boolean replayedFromIdempotency) {}

    public OrchestrationResult submitAndExecute(SubmitCommand command) {
        if (command.conversationId() != null) {
            AiConversation existingConv = conversationService.requireOwnedConversation(
                    command.conversationId(), command.companyId(), command.userId());
            if (existingConv.getStatus() == ConversationStatus.ARCHIVED) {
                throw new InvalidStateTransitionException(
                        "Cannot submit runs to archived conversation: " + command.conversationId());
            }
        }

        boolean includeRag = command.includeRag() != null
                ? command.includeRag()
                : agentProperties.includeRagByDefault();
        int topK = command.topK() != null ? command.topK() : ragProperties.defaultTopK();
        String trimmedQuery = command.query().strip();
        String payloadHash = computePayloadHash(
                command.conversationId(),
                command.createConversation(),
                trimmedQuery,
                includeRag,
                topK,
                command.confirmScopeChange());

        RunRequestSnapshot requestSnapshot = new RunRequestSnapshot(
                trimmedQuery,
                command.conversationId(),
                includeRag,
                topK,
                payloadHash,
                command.confirmScopeChange());
        String requestJson = toJson(requestSnapshot);

        AgentStateMachine.RunCreationOutcome outcome;
        DistributedLockService.LockLease preAcquiredRunLock = null;
        try (DistributedLockService.LockLease ignoredIdemLock = acquireIdempotencyLockIfPresent(
                command.companyId(), command.idempotencyKey())) {
            outcome = stateMachine.findOrCreateRun(
                    command.companyId(),
                    command.userId(),
                    command.conversationId(),
                    command.idempotencyKey(),
                    requestJson,
                    payloadHash
            );

            AiAgentRun candidateRun = outcome.run();
            if (outcome.existingIdempotentReplay()
                    && (candidateRun.getState().isTerminal()
                    || candidateRun.getState() == AgentRunState.WAITING_APPROVAL)) {
                log.atInfo()
                        .addKeyValue("companyId", command.companyId())
                        .addKeyValue("runId", candidateRun.getId())
                        .addKeyValue("state", candidateRun.getState())
                        .log("Returning run via idempotent replay");
                return new OrchestrationResult(candidateRun, true);
            }

            preAcquiredRunLock = acquireRunLockIfAvailable(
                    command.companyId(),
                    candidateRun.getId(),
                    "Agent run " + candidateRun.getId()
                            + " is already executing concurrently; retry once in-flight work completes");
        }

        AiAgentRun run = outcome.run();
        try (DistributedLockService.LockLease ignoredOuterRunLock = preAcquiredRunLock) {
            if (run.getConversationId() == null && command.createConversation()) {
                UUID createdConvId = conversationService.resolveConversationForRun(
                        command.companyId(), command.userId(), null, true, trimmedQuery);
                if (createdConvId != null) {
                    run = stateMachine.attachConversation(run.getId(), command.companyId(), createdConvId);
                }
            }

            AiAgentRun executed = executeFromCurrentState(run, requestSnapshot);
            return new OrchestrationResult(executed, outcome.existingIdempotentReplay());
        }
    }

    public AiAgentRun resumeRun(AiAgentRun run) {
        RunRequestSnapshot requestSnapshot = fromJson(run.getRequestPayload(), RunRequestSnapshot.class);
        return executeFromCurrentState(run, requestSnapshot);
    }

    public AiAgentRun resumeApprovedRun(
            UUID runId,
            long companyId,
            UUID approvalId,
            String toolName,
            String methodCallPayloadJson
    ) {
        AiAgentRun run = stateMachine.getRunForCompany(runId, companyId);
        if (run.getState() != AgentRunState.EXECUTING) {
            throw new InvalidStateTransitionException(
                    "Approved run " + runId + " expected state EXECUTING but was " + run.getState());
        }

        RunRequestSnapshot requestSnapshot = fromJson(run.getRequestPayload(), RunRequestSnapshot.class);
        UUID conversationId = run.getConversationId();
        long userId = run.getUserId();

        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, userId, runId, conversationId);
        try (DistributedLockService.LockLease ignoredRunLock = acquireRunLockIfAvailable(
                companyId,
                runId,
                "Approved agent run " + runId + " is currently locked by another coordination worker")) {

            List<AgentRunContext.ReplayedEntry> priorSuccessfulTools = toolExecutionRepository
                    .findByCompanyIdAndRunIdOrderByCreatedAtAsc(companyId, runId)
                    .stream()
                    .filter(exec -> exec.getStatus() == AiToolExecution.ExecutionStatus.SUCCESS)
                    .map(exec -> new AgentRunContext.ReplayedEntry(
                            exec.getId(),
                            exec.getToolName(),
                            exec.getRequestPayload(),
                            exec.getResponsePayload()
                    ))
                    .toList();

            AgentRunContextHolder.set(new AgentRunContext(runId, companyId, userId, priorSuccessfulTools, jsonMapper));
            executionLoopGuard.openTracker(runId, companyId, agentProperties.maxToolIterations());
            try {
                ContextCheckpointSnapshot contextSnapshot = resolveOrExecuteContextStep(
                        runId, companyId, userId, conversationId, requestSnapshot);
                AgentPlan plan = resolveOrExecutePlanStep(runId, companyId, requestSnapshot, contextSnapshot);
                ScopeContextHolder.set(new ScopePolicyContext(
                        runId, companyId, plan.intent().name(), plan.allowedTools()));

                if (!plan.allowedTools().contains(toolName)) {
                    throw new InvalidStateTransitionException(
                            "Approved tool '" + toolName + "' is outside planned scope " + plan.intent());
                }

                ToolCallback callback = toolRegistry.findCallback(toolName)
                        .orElseThrow(() -> new IllegalStateException(
                                "No registered ToolCallback found for approved action: " + toolName));

                long startNanos = System.nanoTime();
                AiAgentStep synthStep = checkpointService.startStep(
                        runId,
                        companyId,
                        AgentStepType.LLM_SYNTHESIS,
                        "{\"approvedAction\":\"" + toolName + "\",\"approvalId\":\"" + approvalId + "\"}");
                try {
                    callback.call(methodCallPayloadJson);
                    SynthesisCheckpointSnapshot synthesisSnapshot = new SynthesisCheckpointSnapshot(
                            "Human-approved CRM action '" + toolName + "' (approval=" + approvalId
                                    + ") executed and verified.",
                            "hitl-approval",
                            "verified-proposal",
                            0,
                            0);
                    checkpointService.completeStep(
                            synthStep.getId(), companyId, toJson(synthesisSnapshot), elapsedMs(startNanos));

                    stateMachine.transitionExpected(
                            runId, companyId, AgentRunState.EXECUTING, AgentRunState.VERIFYING,
                            null, null, null, null);
                    return verifyAndCompleteRun(
                            runId,
                            companyId,
                            userId,
                            conversationId,
                            requestSnapshot,
                            contextSnapshot,
                            synthesisSnapshot,
                            plan);
                } catch (RuntimeException ex) {
                    checkpointService.failStep(
                            synthStep.getId(), companyId, ex.getMessage(), elapsedMs(startNanos));
                    throw ex;
                }
            } catch (LoopGuardException loopEx) {
                return handleLoopGuardTermination(runId, companyId, userId, loopEx);
            } catch (ConcurrentCoordinationException coordEx) {
                stateMachine.markFailedSafely(runId, companyId, coordEx.getMessage());
                throw coordEx;
            } catch (RuntimeException ex) {
                LoopGuardException nestedLoop = findCause(ex, LoopGuardException.class);
                if (nestedLoop != null) {
                    return handleLoopGuardTermination(runId, companyId, userId, nestedLoop);
                }
                ConcurrentCoordinationException nestedCoord =
                        findCause(ex, ConcurrentCoordinationException.class);
                if (nestedCoord != null) {
                    stateMachine.markFailedSafely(runId, companyId, nestedCoord.getMessage());
                    throw nestedCoord;
                }
                stateMachine.markFailedSafely(runId, companyId, ex.getMessage());
                throw ex;
            } finally {
                ScopeContextHolder.clear();
                LoopGuardContextHolder.clear();
                AgentRunContextHolder.clear();
            }
        } finally {
            CorrelationContextHolder.restore(previousCorrelation);
        }
    }

    private AiAgentRun executeFromCurrentState(AiAgentRun initialRun, RunRequestSnapshot requestSnapshot) {
        UUID runId = initialRun.getId();
        long companyId = initialRun.getCompanyId();
        long userId = initialRun.getUserId();
        UUID conversationId = initialRun.getConversationId();

        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, userId, runId, conversationId);
        try (DistributedLockService.LockLease ignoredRunLock = acquireRunLockIfAvailable(
                companyId,
                runId,
                "Agent run " + runId + " is currently locked by another worker")) {

            AiAgentRun current = stateMachine.getRunForCompany(runId, companyId);
            if (current.getState().isTerminal() || current.getState() == AgentRunState.WAITING_APPROVAL) {
                return current;
            }

            List<AgentRunContext.ReplayedEntry> priorSuccessfulTools = toolExecutionRepository
                    .findByCompanyIdAndRunIdOrderByCreatedAtAsc(companyId, runId)
                    .stream()
                    .filter(exec -> exec.getStatus() == AiToolExecution.ExecutionStatus.SUCCESS)
                    .map(exec -> new AgentRunContext.ReplayedEntry(
                            exec.getId(),
                            exec.getToolName(),
                            exec.getRequestPayload(),
                            exec.getResponsePayload()
                    ))
                    .toList();

            AgentRunContextHolder.set(new AgentRunContext(runId, companyId, userId, priorSuccessfulTools, jsonMapper));
            executionLoopGuard.openTracker(runId, companyId, agentProperties.maxToolIterations());
            ContextCheckpointSnapshot contextSnapshot = null;
            try {
                if (current.getState() == AgentRunState.NEW) {
                    current = stateMachine.transitionExpected(
                            runId, companyId, AgentRunState.NEW, AgentRunState.PLANNING,
                            null, null, null, null);
                }

                contextSnapshot = resolveOrExecuteContextStep(
                        runId, companyId, userId, conversationId, requestSnapshot);

                AgentPlan plan = resolveOrExecutePlanStep(runId, companyId, requestSnapshot, contextSnapshot);
                ScopeContextHolder.set(new ScopePolicyContext(
                        runId, companyId, plan.intent().name(), plan.allowedTools()));

                if (current.getState() == AgentRunState.PLANNING) {
                    current = stateMachine.transitionExpected(
                            runId,
                            companyId,
                            AgentRunState.PLANNING,
                            AgentRunState.EXECUTING,
                            plan.intent().name(),
                            null,
                            null,
                            null
                    );
                }

                SynthesisCheckpointSnapshot synthesisSnapshot = null;
                if (current.getState() == AgentRunState.EXECUTING) {
                    if (plan.confirmationRequired()) {
                        synthesisSnapshot = recordScopeConfirmationEscalation(runId, companyId, userId, plan);
                    } else {
                        synthesisSnapshot = resolveOrExecuteLlmStep(
                                runId, companyId, userId, conversationId, contextSnapshot, plan);
                    }
                    current = stateMachine.transitionExpected(
                            runId, companyId, AgentRunState.EXECUTING, AgentRunState.VERIFYING,
                            null, null, null, null);
                }

                if (current.getState() == AgentRunState.VERIFYING) {
                    if (synthesisSnapshot == null) {
                        synthesisSnapshot = loadCompletedSynthesisSnapshot(runId, companyId);
                    }
                    current = verifyAndCompleteRun(
                            runId, companyId, userId, conversationId,
                            requestSnapshot, contextSnapshot, synthesisSnapshot, plan);
                }

                return current;
            } catch (ApprovalRequiredException approvalEx) {
                return handleApprovalEscalation(runId, companyId, contextSnapshot, approvalEx);
            } catch (LoopGuardException loopEx) {
                return handleLoopGuardTermination(runId, companyId, userId, loopEx);
            } catch (ConcurrentCoordinationException coordEx) {
                stateMachine.markFailedSafely(runId, companyId, coordEx.getMessage());
                throw coordEx;
            } catch (RuntimeException ex) {
                ApprovalRequiredException nestedApproval = findCause(ex, ApprovalRequiredException.class);
                if (nestedApproval != null) {
                    return handleApprovalEscalation(runId, companyId, contextSnapshot, nestedApproval);
                }
                LoopGuardException nestedLoop = findCause(ex, LoopGuardException.class);
                if (nestedLoop != null) {
                    return handleLoopGuardTermination(runId, companyId, userId, nestedLoop);
                }
                ConcurrentCoordinationException nestedCoord =
                        findCause(ex, ConcurrentCoordinationException.class);
                if (nestedCoord != null) {
                    stateMachine.markFailedSafely(runId, companyId, nestedCoord.getMessage());
                    throw nestedCoord;
                }
                stateMachine.markFailedSafely(runId, companyId, ex.getMessage());
                throw ex;
            } finally {
                ScopeContextHolder.clear();
                LoopGuardContextHolder.clear();
                AgentRunContextHolder.clear();
            }
        } finally {
            CorrelationContextHolder.restore(previousCorrelation);
        }
    }

    private DistributedLockService.LockLease acquireIdempotencyLockIfPresent(
            long companyId, String idempotencyKey) {
        if (distributedLockService == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return distributedLockService.acquireOrThrow(
                TenantLockKey.idempotencyLock(companyId, idempotencyKey),
                distributedLockService.properties().idempotencyLockTtlMs(),
                "Concurrent duplicate submission detected for Idempotency-Key '"
                        + idempotencyKey.strip() + "'; retry once active request finishes");
    }

    private DistributedLockService.LockLease acquireRunLockIfAvailable(
            long companyId, UUID runId, String conflictMessage) {
        if (distributedLockService == null) {
            return null;
        }
        return distributedLockService.acquireOrThrow(
                TenantLockKey.runLock(companyId, runId),
                distributedLockService.properties().runLockTtlMs(),
                conflictMessage);
    }

    private AiAgentRun handleApprovalEscalation(
            UUID runId,
            long companyId,
            ContextCheckpointSnapshot contextSnapshot,
            ApprovalRequiredException approvalEx
    ) {
        long startNanos = System.nanoTime();
        String stepInput = toJson(new ApprovalEscalationPayload(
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

        return stateMachine.transition(
                runId,
                companyId,
                AgentRunState.WAITING_APPROVAL,
                null,
                AgentVerificationStatus.PENDING,
                toJson(waitingResponse),
                null);
    }

    private static <T extends Throwable> T findCause(Throwable throwable, Class<T> targetType) {
        Throwable current = throwable;
        while (current != null) {
            if (targetType.isInstance(current)) {
                return targetType.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    private AiAgentRun handleLoopGuardTermination(
            UUID runId, long companyId, long userId, LoopGuardException loopEx) {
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

    private ContextCheckpointSnapshot resolveOrExecuteContextStep(
            UUID runId,
            long companyId,
            long userId,
            UUID conversationId,
            RunRequestSnapshot requestSnapshot
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.CONTEXT_RETRIEVAL);
        if (existing.isPresent()) {
            return fromJson(existing.get().getOutputPayload(), ContextCheckpointSnapshot.class);
        }

        long startNanos = System.nanoTime();
        AiAgentStep step = checkpointService.startStep(
                runId,
                companyId,
                AgentStepType.CONTEXT_RETRIEVAL,
                toJson(requestSnapshot)
        );
        try {
            List<RetrievedChunk> chunks = requestSnapshot.includeRag()
                    ? retrievalService.retrieve(
                            requestSnapshot.query(), requestSnapshot.ragTopK(), null).chunks()
                    : List.of();
            List<String> memoryNotes = memoryService.buildPromptMemoryNotes(companyId, userId, conversationId);

            ContextPolicy policy = ContextPolicy.fromProperties(ragProperties);
            ContextBuilder.BuiltContext built = contextBuilder.buildAgentContext(
                    companyId, requestSnapshot.query(), chunks, memoryNotes, policy);

            ContextCheckpointSnapshot snapshot = new ContextCheckpointSnapshot(
                    built.systemPrompt(),
                    built.userPrompt(),
                    built.citations(),
                    built.injectionWarnings(),
                    chunks.size()
            );
            checkpointService.completeStep(step.getId(), companyId, toJson(snapshot), elapsedMs(startNanos));
            return snapshot;
        } catch (RuntimeException ex) {
            checkpointService.failStep(step.getId(), companyId, ex.getMessage(), elapsedMs(startNanos));
            throw ex;
        }
    }

    private AgentPlan resolveOrExecutePlanStep(
            UUID runId,
            long companyId,
            RunRequestSnapshot requestSnapshot,
            ContextCheckpointSnapshot contextSnapshot
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.PLAN);
        if (existing.isPresent()) {
            PlanOutput saved = fromJson(existing.get().getOutputPayload(), PlanOutput.class);
            if (saved.allowedTools() != null && !saved.allowedTools().isEmpty()) {
                AgentIntent savedIntent = AgentIntent.valueOf(saved.intent());
                planValidator.validateInvariants(savedIntent, saved.allowedTools());
                return new AgentPlan(
                        savedIntent,
                        saved.allowedTools(),
                        Boolean.TRUE.equals(saved.writesPermitted()),
                        Boolean.TRUE.equals(saved.confirmationRequired()),
                        saved.confirmationPrompt());
            }
            // Legacy PLAN checkpoint without allowlist metadata: re-derive deterministically
            return planValidator.buildAndValidate(
                    intentClassifier.classify(requestSnapshot.query(), requestSnapshot.isScopeChangeConfirmed()));
        }

        long startNanos = System.nanoTime();
        String planInput = toJson(new PlanInput(
                requestSnapshot.query(),
                requestSnapshot.includeRag(),
                contextSnapshot.retrievedChunkCount()
        ));
        AiAgentStep step = checkpointService.startStep(runId, companyId, AgentStepType.PLAN, planInput);
        AgentPlan plan = planValidator.buildAndValidate(
                intentClassifier.classify(requestSnapshot.query(), requestSnapshot.isScopeChangeConfirmed()));
        String planOutput = toJson(new PlanOutput(
                plan.intent().name(),
                plan.allowedTools().size(),
                agentProperties.maxToolIterations(),
                plan.allowedTools(),
                plan.writesPermitted(),
                plan.confirmationRequired(),
                plan.confirmationPrompt()
        ));
        checkpointService.completeStep(step.getId(), companyId, planOutput, elapsedMs(startNanos));
        return plan;
    }

    private SynthesisCheckpointSnapshot recordScopeConfirmationEscalation(
            UUID runId,
            long companyId,
            long userId,
            AgentPlan plan
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.LLM_SYNTHESIS);
        if (existing.isPresent()) {
            return fromJson(existing.get().getOutputPayload(), SynthesisCheckpointSnapshot.class);
        }

        long startNanos = System.nanoTime();
        AiAgentStep step = checkpointService.startStep(
                runId,
                companyId,
                AgentStepType.LLM_SYNTHESIS,
                "{\"scopeConfirmationRequired\":true}"
        );
        String clientIp = TenantContextHolder.isPresent() ? TenantContextHolder.get().clientIp() : null;
        auditLogService.recordEvent(
                companyId,
                userId,
                runId,
                "SCOPE_ESCALATION_CONFIRMATION_REQUIRED",
                "agent_run",
                runId.toString(),
                AuditOutcome.ESCALATED,
                clientIp,
                Map.of(
                        "detectedIntent", plan.intent().name(),
                        "confirmationRequired", true));
        String promptMessage = plan.confirmationPrompt() != null && !plan.confirmationPrompt().isBlank()
                ? plan.confirmationPrompt()
                : "Confirmation required before changing scope to perform CRM write operations.";
        SynthesisCheckpointSnapshot snapshot = new SynthesisCheckpointSnapshot(
                promptMessage,
                "planner",
                "scope-policy-guard",
                0,
                0
        );
        checkpointService.completeStep(step.getId(), companyId, toJson(snapshot), elapsedMs(startNanos));
        return snapshot;
    }

    private SynthesisCheckpointSnapshot resolveOrExecuteLlmStep(
            UUID runId,
            long companyId,
            long userId,
            UUID conversationId,
            ContextCheckpointSnapshot contextSnapshot,
            AgentPlan plan
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.LLM_SYNTHESIS);
        if (existing.isPresent()) {
            return fromJson(existing.get().getOutputPayload(), SynthesisCheckpointSnapshot.class);
        }

        long startNanos = System.nanoTime();
        AiAgentStep step = checkpointService.startStep(
                runId,
                companyId,
                AgentStepType.LLM_SYNTHESIS,
                "{\"ragChunks\":" + contextSnapshot.retrievedChunkCount()
                        + ",\"intent\":\"" + plan.intent().name() + "\"}"
        );
        try {
            List<Message> historyMessages = conversationService.loadRecentSpringAiMessages(
                    companyId, userId, conversationId);

            ModelRoutingService.ResolvedChatRoute resolvedRoute =
                    modelRoutingService.resolveChatRoute(companyId);
            AgentCheckpointAdvisor checkpointAdvisor =
                    new AgentCheckpointAdvisor(
                            runId,
                            companyId,
                            userId,
                            resolvedRoute.provider(),
                            resolvedRoute.modelName(),
                            stateMachine,
                            executionLoopGuard,
                            usageTrackingService);
            List<ToolCallback> scopedCallbacks = allowedToolPolicy.filterCallbacks(plan.allowedTools());
            ModelRoutingService.RoutedChatClient routed = modelRoutingService.openChatClient(
                    companyId, List.of(checkpointAdvisor), scopedCallbacks);

            var promptSpec = routed.chatClient()
                    .prompt()
                    .system(contextSnapshot.systemPrompt());
            if (!historyMessages.isEmpty()) {
                promptSpec = promptSpec.messages(historyMessages);
            }

            ChatResponse response = promptSpec
                    .user(contextSnapshot.userPrompt())
                    .call()
                    .chatResponse();

            String answer = extractAnswerText(response);
            ChatResponseMetadata metadata = response != null ? response.getMetadata() : null;
            Usage usage = metadata != null ? metadata.getUsage() : null;
            String modelName = (metadata != null && metadata.getModel() != null)
                    ? metadata.getModel()
                    : routed.route().modelName();

            SynthesisCheckpointSnapshot snapshot = new SynthesisCheckpointSnapshot(
                    answer,
                    routed.route().provider(),
                    modelName,
                    usage != null ? usage.getPromptTokens() : null,
                    usage != null ? usage.getCompletionTokens() : null
            );
            checkpointService.completeStep(step.getId(), companyId, toJson(snapshot), elapsedMs(startNanos));
            return snapshot;
        } catch (ApprovalRequiredException approvalEx) {
            checkpointService.skipStep(
                    step.getId(),
                    companyId,
                    "Paused pending approval " + approvalEx.getApprovalId(),
                    elapsedMs(startNanos));
            throw approvalEx;
        } catch (RuntimeException ex) {
            ApprovalRequiredException nestedApproval = findCause(ex, ApprovalRequiredException.class);
            if (nestedApproval != null) {
                checkpointService.skipStep(
                        step.getId(),
                        companyId,
                        "Paused pending approval " + nestedApproval.getApprovalId(),
                        elapsedMs(startNanos));
                throw nestedApproval;
            }
            checkpointService.failStep(step.getId(), companyId, ex.getMessage(), elapsedMs(startNanos));
            throw ex;
        }
    }

    private SynthesisCheckpointSnapshot loadCompletedSynthesisSnapshot(UUID runId, long companyId) {
        return checkpointService.findCompletedStep(runId, companyId, AgentStepType.LLM_SYNTHESIS)
                .map(step -> fromJson(step.getOutputPayload(), SynthesisCheckpointSnapshot.class))
                .orElse(new SynthesisCheckpointSnapshot("", "unknown", "unknown", null, null));
    }

    private AiAgentRun verifyAndCompleteRun(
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

        StructuredOutputValidator.ValidationResult outputCheck =
                structuredOutputValidator.validateAnswer(synthesisSnapshot.answer());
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
        String verificationNote;
        if (plan.confirmationRequired()) {
            verificationNote = "Scope change confirmation required before mutating CRM data";
        } else if (hasWriteTools) {
            verificationNote = "All CRM write executions verified via read-after-write lookup";
        } else {
            verificationNote = "Read-only / conversational run verified";
        }

        List<UUID> executionIds = toolExecutions.stream().map(AiToolExecution::getId).toList();
        RunResponseSnapshot finalResponse = new RunResponseSnapshot(
                synthesisSnapshot.answer(),
                synthesisSnapshot.provider(),
                synthesisSnapshot.model(),
                contextSnapshot.citations(),
                contextSnapshot.injectionWarnings(),
                executionIds,
                synthesisSnapshot.promptTokens(),
                synthesisSnapshot.completionTokens(),
                verificationNote
        );

        String verifyOutput = toJson(new VerificationOutput(
                verificationStatus, executionIds.size(), hasWriteTools, verificationNote));
        checkpointService.completeStep(verifyStep.getId(), companyId, verifyOutput, elapsedMs(startNanos));

        AiAgentRun completed = stateMachine.transition(
                runId,
                companyId,
                AgentRunState.COMPLETED,
                null,
                verificationStatus,
                toJson(finalResponse),
                null
        );

        if (conversationId != null) {
            conversationService.recordTurnExchange(
                    companyId,
                    userId,
                    conversationId,
                    runId,
                    requestSnapshot.query(),
                    synthesisSnapshot.answer(),
                    toJson(contextSnapshot.citations()),
                    synthesisSnapshot.completionTokens()
            );
        }

        return completed;
    }

    private static String extractAnswerText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text != null ? text : "";
    }

    private static String computePayloadHash(
            UUID conversationId,
            boolean createConversation,
            String query,
            boolean includeRag,
            int ragTopK,
            boolean confirmScopeChange
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String canonical = (conversationId != null ? conversationId.toString() : "none")
                    + "|" + createConversation
                    + "|" + includeRag
                    + "|" + ragTopK
                    + "|" + confirmScopeChange
                    + "|" + query;
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String toJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize agent payload", ex);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return jsonMapper.readValue(json, type);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to deserialize checkpoint payload as " + type.getSimpleName(), ex);
        }
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private record PlanInput(String query, boolean includeRag, int retrievedChunkCount) {}

    private record PlanOutput(
            String intent,
            Integer availableToolCount,
            Integer maxToolIterations,
            Set<String> allowedTools,
            Boolean writesPermitted,
            Boolean confirmationRequired,
            String confirmationPrompt
    ) {}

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
