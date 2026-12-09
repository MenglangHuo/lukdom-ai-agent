package com.bronx.ai.agent.orchestrator;

import com.bronx.ai.agent.domain.AgentRunState;
import com.bronx.ai.agent.domain.AgentStepType;
import com.bronx.ai.agent.domain.AgentVerificationStatus;
import com.bronx.ai.agent.domain.AiAgentRun;
import com.bronx.ai.agent.domain.AiAgentStep;
import com.bronx.ai.agent.state.AgentRunContext;
import com.bronx.ai.agent.state.AgentRunContextHolder;
import com.bronx.ai.agent.state.AgentStateMachine;
import com.bronx.ai.agent.state.StepCheckpointService;
import com.bronx.ai.agent.verification.StructuredOutputValidator;
import com.bronx.ai.agent.verification.VerificationService;
import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import com.bronx.ai.context.ContextBuilder;
import com.bronx.ai.context.ContextPolicy;
import com.bronx.ai.conversation.domain.AiConversation;
import com.bronx.ai.conversation.domain.ConversationStatus;
import com.bronx.ai.conversation.service.ConversationService;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.memory.service.MemoryService;
import com.bronx.ai.observability.UsageTrackingService;
import com.bronx.ai.provider.ModelRoutingService;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.rag.retrieval.DocumentRetrievalService;
import com.bronx.ai.rag.retrieval.RetrievedChunk;
import com.bronx.ai.reliability.guard.ExecutionLoopGuard;
import com.bronx.ai.reliability.guard.LoopGuardContextHolder;
import com.bronx.ai.reliability.guard.LoopGuardException;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import com.bronx.ai.tools.ToolRegistry;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.audit.AiToolExecution;
import com.bronx.ai.tools.audit.AiToolExecutionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable, checkpointed Spring AI orchestrator executing the lifecycle:
 * {@code NEW -> PLANNING -> EXECUTING -> VERIFYING -> COMPLETED | FAILED}
 * with Project 04 memory/history, Project 05 read-after-write verification,
 * Project 06 audit logging, and Project 07 execution/token loop guards.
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
    private final AiToolExecutionRepository toolExecutionRepository;
    private final VerificationService verificationService;
    private final StructuredOutputValidator structuredOutputValidator;
    private final AuditLogService auditLogService;
    private final ExecutionLoopGuard executionLoopGuard;
    private final UsageTrackingService usageTrackingService;
    private final RagProperties ragProperties;
    private final AgentProperties agentProperties;
    private final JsonMapper jsonMapper;

    public AgentOrchestrator(
            AgentStateMachine stateMachine,
            StepCheckpointService checkpointService,
            DocumentRetrievalService retrievalService,
            ContextBuilder contextBuilder,
            ConversationService conversationService,
            MemoryService memoryService,
            ModelRoutingService modelRoutingService,
            ToolRegistry toolRegistry,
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
        this.stateMachine = stateMachine;
        this.checkpointService = checkpointService;
        this.retrievalService = retrievalService;
        this.contextBuilder = contextBuilder;
        this.conversationService = conversationService;
        this.memoryService = memoryService;
        this.modelRoutingService = modelRoutingService;
        this.toolRegistry = toolRegistry;
        this.toolExecutionRepository = toolExecutionRepository;
        this.verificationService = verificationService;
        this.structuredOutputValidator = structuredOutputValidator;
        this.auditLogService = auditLogService;
        this.executionLoopGuard = executionLoopGuard;
        this.usageTrackingService = usageTrackingService;
        this.ragProperties = ragProperties;
        this.agentProperties = agentProperties;
        this.jsonMapper = jsonMapper;
    }

    public record SubmitCommand(
            long companyId,
            long userId,
            UUID conversationId,
            boolean createConversation,
            String idempotencyKey,
            String query,
            Boolean includeRag,
            Integer topK
    ) {}

    public record RunRequestSnapshot(
            String query,
            UUID conversationId,
            boolean includeRag,
            int ragTopK,
            String payloadHash
    ) {}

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
            String verificationNote
    ) {}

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
                command.conversationId(), command.createConversation(), trimmedQuery, includeRag, topK);

        RunRequestSnapshot requestSnapshot = new RunRequestSnapshot(
                trimmedQuery, command.conversationId(), includeRag, topK, payloadHash);
        String requestJson = toJson(requestSnapshot);

        AgentStateMachine.RunCreationOutcome outcome = stateMachine.findOrCreateRun(
                command.companyId(),
                command.userId(),
                command.conversationId(),
                command.idempotencyKey(),
                requestJson,
                payloadHash
        );

        AiAgentRun run = outcome.run();
        if (outcome.existingIdempotentReplay() && run.getState().isTerminal()) {
            log.atInfo()
                    .addKeyValue("companyId", command.companyId())
                    .addKeyValue("runId", run.getId())
                    .addKeyValue("state", run.getState())
                    .log("Returning terminal run via idempotent replay");
            return new OrchestrationResult(run, true);
        }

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

    public AiAgentRun resumeRun(AiAgentRun run) {
        RunRequestSnapshot requestSnapshot = fromJson(run.getRequestPayload(), RunRequestSnapshot.class);
        return executeFromCurrentState(run, requestSnapshot);
    }

    private AiAgentRun executeFromCurrentState(AiAgentRun initialRun, RunRequestSnapshot requestSnapshot) {
        UUID runId = initialRun.getId();
        long companyId = initialRun.getCompanyId();
        long userId = initialRun.getUserId();
        UUID conversationId = initialRun.getConversationId();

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
            AiAgentRun current = initialRun;

            if (current.getState() == AgentRunState.NEW) {
                current = stateMachine.transition(
                        runId, companyId, AgentRunState.PLANNING, null, null, null, null);
            }

            ContextCheckpointSnapshot contextSnapshot = resolveOrExecuteContextStep(
                    runId, companyId, userId, conversationId, requestSnapshot);

            if (current.getState() == AgentRunState.PLANNING) {
                recordPlanCheckpointIfMissing(runId, companyId, requestSnapshot, contextSnapshot);
                current = stateMachine.transition(
                        runId,
                        companyId,
                        AgentRunState.EXECUTING,
                        classifyIntent(requestSnapshot),
                        null,
                        null,
                        null
                );
            }

            SynthesisCheckpointSnapshot synthesisSnapshot = null;
            if (current.getState() == AgentRunState.EXECUTING) {
                synthesisSnapshot = resolveOrExecuteLlmStep(
                        runId, companyId, userId, conversationId, contextSnapshot);
                current = stateMachine.transition(
                        runId, companyId, AgentRunState.VERIFYING, null, null, null, null);
            }

            if (current.getState() == AgentRunState.VERIFYING) {
                if (synthesisSnapshot == null) {
                    synthesisSnapshot = loadCompletedSynthesisSnapshot(runId, companyId);
                }
                current = verifyAndCompleteRun(
                        runId, companyId, userId, conversationId,
                        requestSnapshot, contextSnapshot, synthesisSnapshot);
            }

            return current;
        } catch (LoopGuardException loopEx) {
            return handleLoopGuardTermination(runId, companyId, userId, loopEx);
        } catch (RuntimeException ex) {
            stateMachine.markFailedSafely(runId, companyId, ex.getMessage());
            throw ex;
        } finally {
            LoopGuardContextHolder.clear();
            AgentRunContextHolder.clear();
        }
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

    private void recordPlanCheckpointIfMissing(
            UUID runId,
            long companyId,
            RunRequestSnapshot requestSnapshot,
            ContextCheckpointSnapshot contextSnapshot
    ) {
        if (checkpointService.findCompletedStep(runId, companyId, AgentStepType.PLAN).isPresent()) {
            return;
        }
        long startNanos = System.nanoTime();
        String planInput = toJson(new PlanInput(
                requestSnapshot.query(),
                requestSnapshot.includeRag(),
                contextSnapshot.retrievedChunkCount()
        ));
        AiAgentStep step = checkpointService.startStep(runId, companyId, AgentStepType.PLAN, planInput);
        String planOutput = toJson(new PlanOutput(
                classifyIntent(requestSnapshot),
                toolRegistry.listDescriptors().size(),
                agentProperties.maxToolIterations()
        ));
        checkpointService.completeStep(step.getId(), companyId, planOutput, elapsedMs(startNanos));
    }

    private SynthesisCheckpointSnapshot resolveOrExecuteLlmStep(
            UUID runId,
            long companyId,
            long userId,
            UUID conversationId,
            ContextCheckpointSnapshot contextSnapshot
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
                "{\"ragChunks\":" + contextSnapshot.retrievedChunkCount() + "}"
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
            ModelRoutingService.RoutedChatClient routed = modelRoutingService.openChatClient(
                    companyId, List.of(checkpointAdvisor), List.of(toolRegistry.callbacks()));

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
        } catch (RuntimeException ex) {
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
            SynthesisCheckpointSnapshot synthesisSnapshot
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
        String verificationNote = hasWriteTools
                ? "All CRM write executions verified via read-after-write lookup"
                : "Read-only / conversational run verified";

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

    private static String classifyIntent(RunRequestSnapshot snapshot) {
        return snapshot.includeRag() ? "RAG_AND_TOOLS_CHAT" : "TOOLS_OR_GENERAL_CHAT";
    }

    private static String computePayloadHash(
            UUID conversationId,
            boolean createConversation,
            String query,
            boolean includeRag,
            int ragTopK
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String canonical = (conversationId != null ? conversationId.toString() : "none")
                    + "|" + createConversation + "|" + includeRag + "|" + ragTopK + "|" + query;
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

    private record PlanOutput(String intent, int availableToolCount, int maxToolIterations) {}

    private record VerificationOutput(
            AgentVerificationStatus verificationStatus,
            int toolExecutionCount,
            boolean writeToolsExecuted,
            String note
    ) {}
}
