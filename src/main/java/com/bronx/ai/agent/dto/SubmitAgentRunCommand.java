package com.bronx.ai.agent.dto;

import java.util.UUID;

/**
 * Internal orchestration command created from verified {@code TenantContext} and {@link SubmitAgentRunRequest}.
 */
public record SubmitAgentRunCommand(
        long companyId,
        long userId,
        UUID conversationId,
        boolean createConversation,
        String idempotencyKey,
        String query,
        Boolean includeRag,
        Integer topK,
        boolean confirmScopeChange,
        UiContext uiContext
) {
    public SubmitAgentRunCommand(
            long companyId,
            long userId,
            UUID conversationId,
            boolean createConversation,
            String idempotencyKey,
            String query,
            Boolean includeRag,
            Integer topK
    ) {
        this(companyId, userId, conversationId, createConversation, idempotencyKey, query, includeRag, topK, false, null);
    }

    public SubmitAgentRunCommand(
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
        this(companyId, userId, conversationId, createConversation, idempotencyKey, query, includeRag, topK, confirmScopeChange, null);
    }
}
