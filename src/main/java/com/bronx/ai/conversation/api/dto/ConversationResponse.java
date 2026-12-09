package com.bronx.ai.conversation.api.dto;

import com.bronx.ai.conversation.domain.AiConversation;
import com.bronx.ai.conversation.domain.ConversationStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ConversationResponse(
        UUID id,
        long companyId,
        long userId,
        String title,
        ConversationStatus status,
        Instant createdAt,
        Instant updatedAt,
        List<ConversationMessageDto> messages
) {
    public static ConversationResponse from(AiConversation conversation, List<ConversationMessageDto> messages) {
        return new ConversationResponse(
                conversation.getId(),
                conversation.getCompanyId(),
                conversation.getUserId(),
                conversation.getTitle(),
                conversation.getStatus(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt(),
                messages != null ? messages : List.of()
        );
    }
}
