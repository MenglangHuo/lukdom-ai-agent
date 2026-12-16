package com.bronx.ai.agent.service;

import com.bronx.ai.agent.config.AgentProperties;
import com.bronx.ai.agent.dto.AgentOrchestrationResult;
import com.bronx.ai.agent.dto.AgentPlan;
import com.bronx.ai.agent.dto.AgentRunEventDto;
import com.bronx.ai.agent.dto.ContextCheckpointSnapshot;
import com.bronx.ai.agent.dto.RunRequestSnapshot;
import com.bronx.ai.agent.dto.SubmitAgentRunCommand;
import com.bronx.ai.agent.dto.SynthesisCheckpointSnapshot;
import com.bronx.ai.agent.dto.UiContext;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.mapper.AgentRunMapper;
import com.bronx.ai.agent.service.context.AgentRunContext;
import com.bronx.ai.agent.service.context.AgentRunContextHolder;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.conversation.entity.AiConversation;
import com.bronx.ai.conversation.enums.ConversationStatus;
import com.bronx.ai.conversation.service.ConversationService;
import com.bronx.ai.observability.dto.CorrelationContext;
import com.bronx.ai.observability.context.CorrelationContextHolder;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.reliability.service.ExecutionLoopGuard;
import com.bronx.ai.reliability.context.LoopGuardContextHolder;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.reliability.context.ScopeContextHolder;
import com.bronx.ai.reliability.dto.ScopePolicyContext;
import com.bronx.ai.reliability.service.DistributedLockService;
import com.bronx.ai.reliability.dto.TenantLockKey;
import com.bronx.ai.tools.service.ToolRegistry;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import com.bronx.ai.tools.service.ApprovalExecutionHook.ApprovalRequiredException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Coordinates the durable, checkpointed agent run lifecycle:
 * {@code NEW -> PLANNING -> EXECUTING -> VERIFYING -> COMPLETED | FAILED | WAITING_APPROVAL}
 * across distributed lock fencing, idempotency replay, crash recovery, and HITL approval resumption.
 */
@Service
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);

    private final AgentStateMachine stateMachine;
    private final StepCheckpointService checkpointService;
    private final AgentRunPreparationService preparationService;
    private final AgentLlmExecutionService llmExecutionService;
    private final AgentRunFinalizationService finalizationService;
    private final ConversationService conversationService;
    private final ToolRegistry toolRegistry;
    private final AiToolExecutionRepository toolExecutionRepository;
    private final ExecutionLoopGuard executionLoopGuard;
    private final DistributedLockService distributedLockService;
    private final AgentRunStreamBroker streamBroker;
    private final AgentRunMapper runMapper;
    private final RagProperties ragProperties;
    private final AgentProperties agentProperties;
    private final JsonMapper jsonMapper;

    public AgentOrchestrator(
            AgentStateMachine stateMachine,
            StepCheckpointService checkpointService,
            AgentRunPreparationService preparationService,
            AgentLlmExecutionService llmExecutionService,
            AgentRunFinalizationService finalizationService,
            ConversationService conversationService,
            ToolRegistry toolRegistry,
            AiToolExecutionRepository toolExecutionRepository,
            ExecutionLoopGuard executionLoopGuard,
            DistributedLockService distributedLockService,
            AgentRunStreamBroker streamBroker,
            AgentRunMapper runMapper,
            RagProperties ragProperties,
            AgentProperties agentProperties,
            JsonMapper jsonMapper
    ) {
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.preparationService = Objects.requireNonNull(preparationService, "preparationService");
        this.llmExecutionService = Objects.requireNonNull(llmExecutionService, "llmExecutionService");
        this.finalizationService = Objects.requireNonNull(finalizationService, "finalizationService");
        this.conversationService = Objects.requireNonNull(conversationService, "conversationService");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.toolExecutionRepository = Objects.requireNonNull(toolExecutionRepository, "toolExecutionRepository");
        this.executionLoopGuard = Objects.requireNonNull(executionLoopGuard, "executionLoopGuard");
        this.distributedLockService = Objects.requireNonNull(distributedLockService, "distributedLockService");
        this.streamBroker = Objects.requireNonNull(streamBroker, "streamBroker");
        this.runMapper = Objects.requireNonNull(runMapper, "runMapper");
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties");
        this.agentProperties = Objects.requireNonNull(agentProperties, "agentProperties");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public AgentOrchestrationResult submitAndExecute(SubmitAgentRunCommand command) {
        return submitAndExecute(command, null);
    }

    public AgentOrchestrationResult submitAndExecute(
            SubmitAgentRunCommand command,
            Consumer<AgentRunEventDto> eventListener
    ) {
        if (command.conversationId() != null) {
            AiConversation existingConv = conversationService.requireOwnedConversation(
                    command.conversationId(), command.companyId(), command.userId());
            if (existingConv.getStatus() == ConversationStatus.ARCHIVED) {
                throw new InvalidStateTransitionException(
                        "Cannot submit runs to archived conversation: " + command.conversationId());
            }
        }

        RunRequestSnapshot requestSnapshot = buildRequestSnapshot(command);
        String requestJson = runMapper.toJson(requestSnapshot);

        AgentStateMachine.RunCreationOutcome outcome;
        DistributedLockService.LockLease preAcquiredRunLock;
        // Acquire Redis idempotency lock so duplicate concurrent requests with the same
        // Idempotency-Key cannot race to create two separate runs.
        try (DistributedLockService.LockLease ignoredIdemLock = acquireIdempotencyLockIfPresent(
                command.companyId(), command.idempotencyKey())) {
            outcome = stateMachine.findOrCreateRun(
                    command.companyId(),
                    command.userId(),
                    command.conversationId(),
                    command.idempotencyKey(),
                    requestJson,
                    requestSnapshot.payloadHash()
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
                return new AgentOrchestrationResult(candidateRun, true);
            }

            // Acquire run-level lock BEFORE releasing idempotency lock to close any race window.
            preAcquiredRunLock = acquireRunLock(
                    command.companyId(),
                    candidateRun.getId(),
                    "Agent run " + candidateRun.getId()
                            + " is already executing concurrently; retry once in-flight work completes");
        }

        AiAgentRun run = outcome.run();
        Consumer<AgentRunEventDto> previousListener = streamBroker.bindActiveListener(eventListener);
        try (DistributedLockService.LockLease ignoredOuterRunLock = preAcquiredRunLock) {
            if (run.getConversationId() == null && command.createConversation()) {
                UUID createdConvId = conversationService.resolveConversationForRun(
                        command.companyId(), command.userId(), null, true, requestSnapshot.query());
                if (createdConvId != null) {
                    run = stateMachine.attachConversation(run.getId(), command.companyId(), createdConvId);
                }
            }

            AiAgentRun executed = executeFromCurrentState(run, requestSnapshot);
            return new AgentOrchestrationResult(executed, outcome.existingIdempotentReplay());
        } finally {
            streamBroker.restoreActiveListener(previousListener);
        }
    }

    public AiAgentRun resumeRun(AiAgentRun run) {
        RunRequestSnapshot requestSnapshot = runMapper.fromJson(run.getRequestPayload(), RunRequestSnapshot.class);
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

        RunRequestSnapshot requestSnapshot = runMapper.fromJson(run.getRequestPayload(), RunRequestSnapshot.class);
        UUID conversationId = run.getConversationId();
        long userId = run.getUserId();

        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, userId, runId, conversationId);
        try (DistributedLockService.LockLease ignoredRunLock = acquireRunLock(
                companyId,
                runId,
                "Approved agent run " + runId + " is currently locked by another coordination worker")) {

            openRunContext(runId, companyId, userId);
            try {
                ContextCheckpointSnapshot contextSnapshot = preparationService.resolveOrExecuteContextStep(
                        runId, companyId, userId, conversationId, requestSnapshot);
                AgentPlan plan = preparationService.resolveOrExecutePlanStep(
                        runId, companyId, requestSnapshot, contextSnapshot);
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
                var synthStep = checkpointService.startStep(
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
                            synthStep.getId(), companyId, runMapper.toJson(synthesisSnapshot), elapsedMs(startNanos));

                    stateMachine.transitionExpected(
                            runId, companyId, AgentRunState.EXECUTING, AgentRunState.VERIFYING,
                            null, null, null, null);
                    return finalizationService.verifyAndCompleteRun(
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
            } catch (RuntimeException ex) {
                return handleExecutionException(runId, companyId, userId, null, ex, false);
            } finally {
                clearExecutionContexts();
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

        // Intentionally NOT @Transactional: never hold DB connections across slow LLM or CRM HTTP calls.
        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, userId, runId, conversationId);
        try (DistributedLockService.LockLease ignoredRunLock = acquireRunLock(
                companyId,
                runId,
                "Agent run " + runId + " is currently locked by another worker")) {

            AiAgentRun current = stateMachine.getRunForCompany(runId, companyId);
            if (current.getState().isTerminal() || current.getState() == AgentRunState.WAITING_APPROVAL) {
                return current;
            }

            //Track worked tool & usage token
            openRunContext(runId, companyId, userId);
            ContextCheckpointSnapshot contextSnapshot = null;
            try {
                if (current.getState() == AgentRunState.NEW) {
                    current = stateMachine.transitionExpected(
                            runId, companyId, AgentRunState.NEW, AgentRunState.PLANNING,
                            null, null, null, null);
                }

                //return to frontend as streaming
                streamBroker.emitProgress(
                        runId,
                        companyId,
                        "run.started",
                        current.getState(),
                        null,
                        "Agent run execution started",
                        null);

                contextSnapshot = preparationService.resolveOrExecuteContextStep(
                        runId, companyId, userId, conversationId, requestSnapshot);


                // Resolve User query classify intent prompt, setup tools and validate (GENERAL CHAT,ANALYZE,ORDER,INVOICE,PAYMENT ISSUE,...)
                AgentPlan plan = preparationService.resolveOrExecutePlanStep(
                        runId, companyId, requestSnapshot, contextSnapshot);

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
                            null);
                }

                SynthesisCheckpointSnapshot synthesisSnapshot = null;

                //LOOP ?
                if (current.getState() == AgentRunState.EXECUTING) {
                    if (plan.confirmationRequired()) {
                        synthesisSnapshot = preparationService.recordScopeConfirmationEscalation(
                                runId, companyId, userId, plan);
                    } else {
                        synthesisSnapshot = llmExecutionService.resolveOrExecuteLlmStep(
                                runId, companyId, userId, conversationId, contextSnapshot, plan);
                    }
                    current = stateMachine.transitionExpected(
                            runId, companyId, AgentRunState.EXECUTING, AgentRunState.VERIFYING,
                            null, null, null, null);
                }

                if (current.getState() == AgentRunState.VERIFYING) {
                    if (synthesisSnapshot == null) {
                        synthesisSnapshot = llmExecutionService.loadCompletedSynthesisSnapshot(runId, companyId);
                    }
                    current = finalizationService.verifyAndCompleteRun(
                            runId, companyId, userId, conversationId,
                            requestSnapshot, contextSnapshot, synthesisSnapshot, plan);
                }

                return current;
            } catch (RuntimeException ex) {
                return handleExecutionException(runId, companyId, userId, contextSnapshot, ex, true);
            } finally {
                clearExecutionContexts();
            }
        } finally {
            CorrelationContextHolder.restore(previousCorrelation);
        }
    }

    private void openRunContext(UUID runId, long companyId, long userId) {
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
        AgentRunContextHolder.set(
                new AgentRunContext(runId, companyId, userId, priorSuccessfulTools, jsonMapper));
        executionLoopGuard.openTracker(runId, companyId, agentProperties.maxToolIterations());
    }

    private static void clearExecutionContexts() {
        ScopeContextHolder.clear();
        LoopGuardContextHolder.clear();
        AgentRunContextHolder.clear();
    }

    private AiAgentRun handleExecutionException(
            UUID runId,
            long companyId,
            long userId,
            ContextCheckpointSnapshot contextSnapshot,
            RuntimeException ex,
            boolean handleApprovalEscalation
    ) {
        if (handleApprovalEscalation) {
            ApprovalRequiredException approvalEx = findCause(ex, ApprovalRequiredException.class);
            if (approvalEx != null) {
                return finalizationService.handleApprovalEscalation(runId, companyId, contextSnapshot, approvalEx);
            }
        }
        LoopGuardException loopEx = findCause(ex, LoopGuardException.class);
        if (loopEx != null) {
            return finalizationService.handleLoopGuardTermination(runId, companyId, userId, loopEx);
        }
        ConcurrentCoordinationException coordEx = findCause(ex, ConcurrentCoordinationException.class);
        if (coordEx != null) {
            stateMachine.markFailedSafely(runId, companyId, coordEx.getMessage());
            throw coordEx;
        }
        stateMachine.markFailedSafely(runId, companyId, ex.getMessage());
        throw ex;
    }

    private RunRequestSnapshot buildRequestSnapshot(SubmitAgentRunCommand command) {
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
                command.confirmScopeChange(),
                command.uiContext());
        return new RunRequestSnapshot(
                trimmedQuery,
                command.conversationId(),
                includeRag,
                topK,
                payloadHash,
                command.confirmScopeChange(),
                command.uiContext());
    }

    private DistributedLockService.LockLease acquireIdempotencyLockIfPresent(
            long companyId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return distributedLockService.acquireOrThrow(
                TenantLockKey.idempotencyLock(companyId, idempotencyKey),
                distributedLockService.properties().idempotencyLockTtlMs(),
                "Concurrent duplicate submission detected for Idempotency-Key '"
                        + idempotencyKey.strip() + "'; retry once active request finishes");
    }

    private DistributedLockService.LockLease acquireRunLock(
            long companyId, UUID runId, String conflictMessage) {
        return distributedLockService.acquireOrThrow(
                TenantLockKey.runLock(companyId, runId),
                distributedLockService.properties().runLockTtlMs(),
                conflictMessage);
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

    private static String computePayloadHash(
            UUID conversationId,
            boolean createConversation,
            String query,
            boolean includeRag,
            int ragTopK,
            boolean confirmScopeChange,
            UiContext uiContext
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String uiCanonical = uiContext == null
                    ? "none"
                    : safePart(uiContext.route()) + ":" + safePart(uiContext.entityType()) + ":" + safePart(uiContext.entityId());
            String canonical = (conversationId != null ? conversationId.toString() : "none")
                    + "|" + createConversation
                    + "|" + includeRag
                    + "|" + ragTopK
                    + "|" + confirmScopeChange
                    + "|" + uiCanonical
                    + "|" + query;
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String safePart(String value) {
        return value == null || value.isBlank() ? "" : value.strip();
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
