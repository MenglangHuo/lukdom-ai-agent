package com.bronx.ai.agent.service;

import com.bronx.ai.agent.config.AgentProperties;
import com.bronx.ai.agent.dto.AgentPlan;
import com.bronx.ai.agent.dto.ContextCheckpointSnapshot;
import com.bronx.ai.agent.dto.RunRequestSnapshot;
import com.bronx.ai.agent.dto.SynthesisCheckpointSnapshot;
import com.bronx.ai.agent.dto.UiContext;
import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentIntent;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.mapper.AgentRunMapper;
import com.bronx.ai.agent.service.planner.IntentClassifier;
import com.bronx.ai.agent.service.planner.PlanValidator;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.context.service.ContextBuilder;
import com.bronx.ai.context.dto.ContextPolicy;
import com.bronx.ai.memory.service.MemoryService;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.rag.service.DocumentRetrievalService;
import com.bronx.ai.rag.dto.RetrievedChunk;
import com.bronx.ai.security.context.TenantContextHolder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Handles checkpointed pre-execution preparation for an agent run:
 * {@code CONTEXT_RETRIEVAL}, deterministic {@code PLAN} validation, and
 * read-to-write scope confirmation escalation.
 */
@Service
public class AgentRunPreparationService {

    private final StepCheckpointService checkpointService;
    private final DocumentRetrievalService retrievalService;
    private final MemoryService memoryService;
    private final ContextBuilder contextBuilder;
    private final IntentClassifier intentClassifier;
    private final PlanValidator planValidator;
    private final AuditLogService auditLogService;
    private final AgentRunMapper runMapper;
    private final AgentRunStreamBroker streamBroker;
    private final RagProperties ragProperties;
    private final AgentProperties agentProperties;

    public AgentRunPreparationService(
            StepCheckpointService checkpointService,
            DocumentRetrievalService retrievalService,
            MemoryService memoryService,
            ContextBuilder contextBuilder,
            IntentClassifier intentClassifier,
            PlanValidator planValidator,
            AuditLogService auditLogService,
            AgentRunMapper runMapper,
            AgentRunStreamBroker streamBroker,
            RagProperties ragProperties,
            AgentProperties agentProperties
    ) {
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.retrievalService = Objects.requireNonNull(retrievalService, "retrievalService");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.contextBuilder = Objects.requireNonNull(contextBuilder, "contextBuilder");
        this.intentClassifier = Objects.requireNonNull(intentClassifier, "intentClassifier");
        this.planValidator = Objects.requireNonNull(planValidator, "planValidator");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
        this.runMapper = Objects.requireNonNull(runMapper, "runMapper");
        this.streamBroker = Objects.requireNonNull(streamBroker, "streamBroker");
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties");
        this.agentProperties = Objects.requireNonNull(agentProperties, "agentProperties");
    }

    public ContextCheckpointSnapshot resolveOrExecuteContextStep(
            UUID runId,
            long companyId,
            long userId,
            UUID conversationId,
            RunRequestSnapshot requestSnapshot
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.CONTEXT_RETRIEVAL);
        if (existing.isPresent()) {
            return runMapper.fromJson(existing.get().getOutputPayload(), ContextCheckpointSnapshot.class);
        }

        long startNanos = System.nanoTime();
        AiAgentStep step = checkpointService.startStep(
                runId,
                companyId,
                AgentStepType.CONTEXT_RETRIEVAL,
                runMapper.toJson(requestSnapshot)
        );

        try {

            List<RetrievedChunk> chunks = requestSnapshot.includeRag()
                    ? retrievalService.retrieve(
                            requestSnapshot.query(), requestSnapshot.ragTopK(), null).chunks()
                    : List.of();

            List<String> memoryNotes = new ArrayList<>(
                    memoryService.buildPromptMemoryNotes(companyId, userId, conversationId));

            String uiNote = buildUiContextNote(requestSnapshot.uiContext());
            if (uiNote != null) {
                memoryNotes.add(uiNote);
            }

            boolean companyAdmin = TenantContextHolder.isPresent()
                    && TenantContextHolder.get().isCompanyAdmin();

            ContextPolicy policy = ContextPolicy.fromProperties(ragProperties);
            ContextBuilder.BuiltContext built = contextBuilder.buildAgentContext(
                    companyId, userId, companyAdmin, requestSnapshot.query(), chunks, memoryNotes, policy);

            ContextCheckpointSnapshot snapshot = new ContextCheckpointSnapshot(
                    built.systemPrompt(),
                    built.userPrompt(),
                    built.citations(),
                    built.injectionWarnings(),
                    chunks.size()
            );

            checkpointService.completeStep(
                    step.getId(), companyId, runMapper.toJson(snapshot), elapsedMs(startNanos));

            streamBroker.emitProgress(
                    runId,
                    companyId,
                    "step.completed",
                    AgentRunState.PLANNING,
                    AgentStepType.CONTEXT_RETRIEVAL.name(),
                    "Assembled context (" + chunks.size() + " RAG chunk(s))",
                    null);
            return snapshot;
        } catch (RuntimeException ex) {
            checkpointService.failStep(step.getId(), companyId, ex.getMessage(), elapsedMs(startNanos));
            throw ex;
        }
    }

    public AgentPlan resolveOrExecutePlanStep(
            UUID runId,
            long companyId,
            RunRequestSnapshot requestSnapshot,
            ContextCheckpointSnapshot contextSnapshot
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.PLAN);
        if (existing.isPresent()) {
            PlanOutput saved = runMapper.fromJson(existing.get().getOutputPayload(), PlanOutput.class);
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
            return planValidator.buildAndValidate(
                    intentClassifier.classify(requestSnapshot.query(), requestSnapshot.isScopeChangeConfirmed()));
        }

        long startNanos = System.nanoTime();
        String planInput = runMapper.toJson(new PlanInput(
                requestSnapshot.query(),
                requestSnapshot.includeRag(),
                contextSnapshot.retrievedChunkCount()
        ));
        AiAgentStep step = checkpointService.startStep(runId, companyId, AgentStepType.PLAN, planInput);

        // classify user query to analyze dashboard,general chat, or other intent and determine allowed tool set
        AgentPlan plan = planValidator.buildAndValidate(
                intentClassifier.classify(requestSnapshot.query(), requestSnapshot.isScopeChangeConfirmed()));

        String planOutput = runMapper.toJson(new PlanOutput(
                plan.intent().name(),
                plan.allowedTools().size(),
                agentProperties.maxToolIterations(),
                plan.allowedTools(),
                plan.writesPermitted(),
                plan.confirmationRequired(),
                plan.confirmationPrompt()
        ));

        checkpointService.completeStep(step.getId(), companyId, planOutput, elapsedMs(startNanos));
        streamBroker.emitProgress(
                runId,
                companyId,
                "step.completed",
                AgentRunState.PLANNING,
                AgentStepType.PLAN.name(),
                "Planned intent " + plan.intent().name() + " with " + plan.allowedTools().size() + " allowed tool(s)",
                null);
        return plan;
    }

    public SynthesisCheckpointSnapshot recordScopeConfirmationEscalation(
            UUID runId,
            long companyId,
            long userId,
            AgentPlan plan
    ) {
        Optional<AiAgentStep> existing = checkpointService.findCompletedStep(
                runId, companyId, AgentStepType.LLM_SYNTHESIS);
        if (existing.isPresent()) {
            return runMapper.fromJson(existing.get().getOutputPayload(), SynthesisCheckpointSnapshot.class);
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
        checkpointService.completeStep(
                step.getId(), companyId, runMapper.toJson(snapshot), elapsedMs(startNanos));
        return snapshot;
    }

    private static String buildUiContextNote(UiContext uiContext) {
        if (uiContext == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder("Active Dashboard UI Context (untrusted advisory hint):");
        boolean hasDetail = false;
        if (uiContext.route() != null && !uiContext.route().isBlank()) {
            sb.append(" route=").append(uiContext.route().strip());
            hasDetail = true;
        }
        if (uiContext.entityType() != null && !uiContext.entityType().isBlank()) {
            sb.append(" entityType=").append(uiContext.entityType().strip());
            hasDetail = true;
        }
        if (uiContext.entityId() != null && !uiContext.entityId().isBlank()) {
            sb.append(" entityId=").append(uiContext.entityId().strip());
            hasDetail = true;
        }
        return hasDetail ? sb.toString() : null;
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
}
