package com.bronx.ai.agent.service;

import com.bronx.ai.agent.dto.AgentPlan;
import com.bronx.ai.agent.dto.ContextCheckpointSnapshot;
import com.bronx.ai.agent.dto.SynthesisCheckpointSnapshot;
import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.mapper.AgentRunMapper;
import com.bronx.ai.agent.service.context.AgentCheckpointAdvisor;
import com.bronx.ai.agent.service.planner.AllowedToolPolicy;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.conversation.service.ConversationService;
import com.bronx.ai.observability.service.UsageTrackingService;
import com.bronx.ai.provider.service.ModelRoutingService;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.reliability.service.ExecutionLoopGuard;
import com.bronx.ai.tools.service.ApprovalExecutionHook.ApprovalRequiredException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

/**
 * Executes checkpointed Spring AI {@code ChatClient} turns with capability-attenuated
 * {@link AllowedToolPolicy} callbacks and {@link AgentCheckpointAdvisor} telemetry/loop tracking.
 */
@Service
public class AgentLlmExecutionService {

    private static final Logger log = LoggerFactory.getLogger(AgentLlmExecutionService.class);

    private final StepCheckpointService checkpointService;
    private final ConversationService conversationService;
    private final ModelRoutingService modelRoutingService;
    private final AllowedToolPolicy allowedToolPolicy;
    private final AgentStateMachine stateMachine;
    private final ExecutionLoopGuard executionLoopGuard;
    private final UsageTrackingService usageTrackingService;
    private final AgentRunMapper runMapper;
    private final AgentRunStreamBroker streamBroker;

    public AgentLlmExecutionService(
            StepCheckpointService checkpointService,
            ConversationService conversationService,
            ModelRoutingService modelRoutingService,
            AllowedToolPolicy allowedToolPolicy,
            AgentStateMachine stateMachine,
            ExecutionLoopGuard executionLoopGuard,
            UsageTrackingService usageTrackingService,
            AgentRunMapper runMapper,
            AgentRunStreamBroker streamBroker
    ) {
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.conversationService = Objects.requireNonNull(conversationService, "conversationService");
        this.modelRoutingService = Objects.requireNonNull(modelRoutingService, "modelRoutingService");
        this.allowedToolPolicy = Objects.requireNonNull(allowedToolPolicy, "allowedToolPolicy");
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.executionLoopGuard = Objects.requireNonNull(executionLoopGuard, "executionLoopGuard");
        this.usageTrackingService = Objects.requireNonNull(usageTrackingService, "usageTrackingService");
        this.runMapper = Objects.requireNonNull(runMapper, "runMapper");
        this.streamBroker = Objects.requireNonNull(streamBroker, "streamBroker");
    }

    public SynthesisCheckpointSnapshot resolveOrExecuteLlmStep(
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
            return runMapper.fromJson(existing.get().getOutputPayload(), SynthesisCheckpointSnapshot.class);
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

            List<ToolCallback> scopedCallbacks = allowedToolPolicy.filterCallbacks(plan.allowedTools());

            ModelRoutingService.ResolvedChatRoute primaryRoute =
                    modelRoutingService.resolveChatRoute(companyId);

            int initialToolCalls = stateMachine.getRunForCompany(runId, companyId).getToolCallCount();

            ModelRoutingService.ResolvedChatRoute activeRoute = primaryRoute;
            ChatResponse response;

            try {
                response = executeChatRoute(
                        runId, companyId, userId, primaryRoute, historyMessages, contextSnapshot, scopedCallbacks);
            } catch (RuntimeException primaryEx) {
                if (isControlFlowAbort(primaryEx)
                        || stateMachine.getRunForCompany(runId, companyId).getToolCallCount() > initialToolCalls) {
                    throw primaryEx;
                }
                Optional<ModelRoutingService.ResolvedChatRoute> fallbackRoute =
                        modelRoutingService.resolveFallbackChatRoute(primaryRoute.providerType());
                if (fallbackRoute.isEmpty()) {
                    throw primaryEx;
                }
                activeRoute = fallbackRoute.get();
                log.atWarn()
                        .addKeyValue("companyId", companyId)
                        .addKeyValue("runId", runId)
                        .addKeyValue("primaryProvider", primaryRoute.provider())
                        .addKeyValue("fallbackProvider", activeRoute.provider())
                        .addKeyValue("reason", primaryEx.getMessage())
                        .log("Primary AI chat provider failed before any tool call; failing over to fallback provider");
                response = executeChatRoute(
                        runId, companyId, userId, activeRoute, historyMessages, contextSnapshot, scopedCallbacks);
            }

            String answer = extractAnswerText(response);
            ChatResponseMetadata metadata = response != null ? response.getMetadata() : null;
            Usage usage = metadata != null ? metadata.getUsage() : null;
            String modelName = (metadata != null && metadata.getModel() != null)
                    ? metadata.getModel()
                    : activeRoute.modelName();

            SynthesisCheckpointSnapshot snapshot = new SynthesisCheckpointSnapshot(
                    answer,
                    activeRoute.provider(),
                    modelName,
                    usage != null ? usage.getPromptTokens() : null,
                    usage != null ? usage.getCompletionTokens() : null
            );
            checkpointService.completeStep(
                    step.getId(), companyId, runMapper.toJson(snapshot), elapsedMs(startNanos));
            streamBroker.emitProgress(
                    runId,
                    companyId,
                    "step.completed",
                    AgentRunState.EXECUTING,
                    AgentStepType.LLM_SYNTHESIS.name(),
                    "Completed LLM synthesis (" + activeRoute.provider() + "/" + modelName + ")",
                    null);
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

    private ChatResponse executeChatRoute(
            UUID runId,
            long companyId,
            long userId,
            ModelRoutingService.ResolvedChatRoute route,
            List<Message> historyMessages,
            ContextCheckpointSnapshot contextSnapshot,
            List<ToolCallback> scopedCallbacks
    ) {
        AgentCheckpointAdvisor checkpointAdvisor = new AgentCheckpointAdvisor(
                runId,
                companyId,
                userId,
                route.provider(),
                route.modelName(),
                stateMachine,
                executionLoopGuard,
                usageTrackingService);

        ModelRoutingService.RoutedChatClient routed = modelRoutingService.openChatClientForRoute(
                route, List.of(checkpointAdvisor), scopedCallbacks);

        var promptSpec = routed.chatClient()
                .prompt()
                .system(contextSnapshot.systemPrompt());
        if (!historyMessages.isEmpty()) {
            promptSpec = promptSpec.messages(historyMessages);
        }
        return promptSpec
                .user(contextSnapshot.userPrompt())
                .call()
                .chatResponse();
    }

    private static boolean isControlFlowAbort(RuntimeException ex) {
        return ex instanceof ApprovalRequiredException
                || ex instanceof LoopGuardException
                || ex instanceof ConcurrentCoordinationException
                || findCause(ex, ApprovalRequiredException.class) != null
                || findCause(ex, LoopGuardException.class) != null
                || findCause(ex, ConcurrentCoordinationException.class) != null;
    }

    public SynthesisCheckpointSnapshot loadCompletedSynthesisSnapshot(UUID runId, long companyId) {
        return checkpointService.findCompletedStep(runId, companyId, AgentStepType.LLM_SYNTHESIS)
                .map(step -> runMapper.fromJson(step.getOutputPayload(), SynthesisCheckpointSnapshot.class))
                .orElse(new SynthesisCheckpointSnapshot("", "unknown", "unknown", null, null));
    }

    private static String extractAnswerText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text != null ? text : "";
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

    private static int elapsedMs(long startNanos) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
