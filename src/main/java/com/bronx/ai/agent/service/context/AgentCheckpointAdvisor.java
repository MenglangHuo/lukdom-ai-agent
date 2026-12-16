package com.bronx.ai.agent.service.context;

import com.bronx.ai.agent.service.AgentStateMachine;
import com.bronx.ai.observability.service.UsageTrackingService;
import com.bronx.ai.reliability.service.ExecutionLoopGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.Ordered;

import java.util.UUID;

/**
 * Spring AI {@link CallAdvisor} attached to agent {@code ChatClient} calls to enforce
 * loop/budget guardrails, increment iteration counts, and persist {@code ai_usage_records}.
 */
public final class AgentCheckpointAdvisor implements CallAdvisor {

    private static final Logger log = LoggerFactory.getLogger(AgentCheckpointAdvisor.class);

    private final UUID runId;
    private final long companyId;
    private final long userId;
    private final String provider;
    private final String configuredModel;
    private final AgentStateMachine stateMachine;
    private final ExecutionLoopGuard loopGuard;
    private final UsageTrackingService usageTrackingService;

    public AgentCheckpointAdvisor(
            UUID runId,
            long companyId,
            long userId,
            String provider,
            String configuredModel,
            AgentStateMachine stateMachine,
            ExecutionLoopGuard loopGuard,
            UsageTrackingService usageTrackingService
    ) {
        this.runId = runId;
        this.companyId = companyId;
        this.userId = userId;
        this.provider = provider;
        this.configuredModel = configuredModel;
        this.stateMachine = stateMachine;
        this.loopGuard = loopGuard;
        this.usageTrackingService = usageTrackingService;
    }

    @Override
    public String getName() {
        return "BronxAgentCheckpointAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 500;
    }

    @Override
    public ChatClientResponse adviseCall(
            ChatClientRequest chatClientRequest,
            CallAdvisorChain callAdvisorChain
    ) {
        loopGuard.beforeLlmTurn();
        stateMachine.incrementIteration(runId, companyId);

        long startNanos = System.nanoTime();
        ChatClientResponse response = callAdvisorChain.nextCall(chatClientRequest);
        int latencyMs = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNanos) / 1_000_000L);

        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse != null) {
            ChatResponseMetadata metadata = chatResponse.getMetadata();
            Usage usage = metadata != null ? metadata.getUsage() : null;
            String modelName = (metadata != null && metadata.getModel() != null)
                    ? metadata.getModel()
                    : configuredModel;
            Integer promptTokens = usage != null ? usage.getPromptTokens() : null;
            Integer completionTokens = usage != null ? usage.getCompletionTokens() : null;
            Integer totalTokens = usage != null ? usage.getTotalTokens() : null;

            int recordedTotal = usageTrackingService.recordUsage(
                    companyId,
                    userId,
                    runId,
                    provider,
                    modelName,
                    "CHAT_TURN",
                    promptTokens,
                    completionTokens,
                    totalTokens,
                    latencyMs
            );

            log.atInfo()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("runId", runId)
                    .addKeyValue("model", modelName)
                    .addKeyValue("promptTokens", promptTokens)
                    .addKeyValue("completionTokens", completionTokens)
                    .addKeyValue("totalTokens", recordedTotal)
                    .log("Completed ChatClient advisor turn");

            loopGuard.recordLlmTokens(recordedTotal);
        }
        return response;
    }
}
