package com.bronx.ai.agent.orchestrator;

import com.bronx.ai.agent.state.AgentStateMachine;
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
 * Spring AI {@link CallAdvisor} attached to agent {@code ChatClient} calls to record
 * iteration counts and structured token-usage telemetry against the active {@code AiAgentRun}.
 */
public final class AgentCheckpointAdvisor implements CallAdvisor {

    private static final Logger log = LoggerFactory.getLogger(AgentCheckpointAdvisor.class);

    private final UUID runId;
    private final long companyId;
    private final AgentStateMachine stateMachine;

    public AgentCheckpointAdvisor(
            UUID runId,
            long companyId,
            AgentStateMachine stateMachine
    ) {
        this.runId = runId;
        this.companyId = companyId;
        this.stateMachine = stateMachine;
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
        stateMachine.incrementIteration(runId, companyId);
        ChatClientResponse response = callAdvisorChain.nextCall(chatClientRequest);

        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse != null) {
            ChatResponseMetadata metadata = chatResponse.getMetadata();
            Usage usage = metadata != null ? metadata.getUsage() : null;
            log.atInfo()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("runId", runId)
                    .addKeyValue("model", metadata != null ? metadata.getModel() : null)
                    .addKeyValue("promptTokens", usage != null ? usage.getPromptTokens() : null)
                    .addKeyValue("completionTokens", usage != null ? usage.getCompletionTokens() : null)
                    .log("Completed ChatClient advisor turn");
        }
        return response;
    }
}
