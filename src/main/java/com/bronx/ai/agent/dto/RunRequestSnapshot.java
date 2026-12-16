package com.bronx.ai.agent.dto;

import java.util.UUID;

/**
 * Persistent JSONB request snapshot stored on {@code ai_agent_runs.request_payload} for
 * idempotency payload-hash validation and crash recovery replay.
 */
public record RunRequestSnapshot(
        String query,
        UUID conversationId,
        boolean includeRag,
        int ragTopK,
        String payloadHash,
        Boolean confirmScopeChange,
        UiContext uiContext
) {
    public RunRequestSnapshot(
            String query,
            UUID conversationId,
            boolean includeRag,
            int ragTopK,
            String payloadHash,
            Boolean confirmScopeChange
    ) {
        this(query, conversationId, includeRag, ragTopK, payloadHash, confirmScopeChange, null);
    }

    public boolean isScopeChangeConfirmed() {
        return Boolean.TRUE.equals(confirmScopeChange);
    }
}
