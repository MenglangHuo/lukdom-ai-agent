package com.bronx.ai.agent.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record SubmitAgentRunRequest(
        @NotBlank(message = "query must not be blank")
        @Size(max = 8000, message = "query must not exceed 8000 characters")
        String query,
        UUID conversationId,
        @Size(max = 128, message = "idempotencyKey must not exceed 128 characters")
        String idempotencyKey,
        Boolean includeRag,
        @Min(1) @Max(20) Integer topK,
        Boolean createConversation,
        Boolean confirmScopeChange
) {
    public SubmitAgentRunRequest(
            String query,
            UUID conversationId,
            String idempotencyKey,
            Boolean includeRag,
            Integer topK
    ) {
        this(query, conversationId, idempotencyKey, includeRag, topK, null, null);
    }

    public SubmitAgentRunRequest(
            String query,
            UUID conversationId,
            String idempotencyKey,
            Boolean includeRag,
            Integer topK,
            Boolean createConversation
    ) {
        this(query, conversationId, idempotencyKey, includeRag, topK, createConversation, null);
    }
}
