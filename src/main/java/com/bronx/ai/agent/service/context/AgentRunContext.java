package com.bronx.ai.agent.service.context;

import com.bronx.ai.tools.service.ToolExecutionHook.ReplayedToolSuccess;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Thread-scoped execution context for an active {@code AiAgentRun}, carrying
 * pre-committed tool outputs for deterministic replay after crash recovery.
 * Uses structural {@link JsonNode} matching so PostgreSQL JSONB key reordering/spacing
 * never breaks deterministic replay.
 */
public final class AgentRunContext {

    private record ReplayKey(String toolName, JsonNode requestTree) {}

    private final UUID runId;
    private final long companyId;
    private final long userId;
    private final JsonMapper jsonMapper;
    private final Map<ReplayKey, Deque<ReplayedToolSuccess>> replayQueueByCall = new HashMap<>();

    public AgentRunContext(
            UUID runId,
            long companyId,
            long userId,
            List<ReplayedEntry> completedToolExecutions,
            JsonMapper jsonMapper
    ) {
        this.runId = runId;
        this.companyId = companyId;
        this.userId = userId;
        this.jsonMapper = jsonMapper;
        if (completedToolExecutions != null) {
            for (ReplayedEntry entry : completedToolExecutions) {
                ReplayKey key = new ReplayKey(entry.toolName(), parseTree(entry.requestPayload()));
                replayQueueByCall
                        .computeIfAbsent(key, ignored -> new ArrayDeque<>())
                        .addLast(new ReplayedToolSuccess(entry.executionId(), entry.responsePayload()));
            }
        }
    }

    public record ReplayedEntry(
            UUID executionId,
            String toolName,
            String requestPayload,
            String responsePayload
    ) {}

    public UUID runId() {
        return runId;
    }

    public long companyId() {
        return companyId;
    }

    public long userId() {
        return userId;
    }

    public synchronized Optional<ReplayedToolSuccess> consumeReplay(
            String toolName,
            String requestPayload
    ) {
        Deque<ReplayedToolSuccess> queue = replayQueueByCall.get(
                new ReplayKey(toolName, parseTree(requestPayload)));
        if (queue == null || queue.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(queue.removeFirst());
    }

    private JsonNode parseTree(String json) {
        if (json == null || json.isBlank()) {
            return NullNode.getInstance();
        }
        try {
            return jsonMapper.readTree(json);
        } catch (Exception ex) {
            return jsonMapper.stringNode(json.strip());
        }
    }
}
