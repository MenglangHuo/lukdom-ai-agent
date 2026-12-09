package com.bronx.ai.conversation.api.dto;

import com.bronx.ai.conversation.domain.AiMessage;
import com.bronx.ai.conversation.domain.MessageRole;

import java.time.Instant;
import java.util.UUID;

public record ConversationMessageDto(
        UUID id,
        MessageRole role,
        String content,
        Integer tokenCount,
        Instant createdAt
) {
    public static ConversationMessageDto from(AiMessage message) {
        return new ConversationMessageDto(
                message.getId(),
                message.getRole(),
                message.getContent(),
                message.getTokenCount(),
                message.getCreatedAt()
        );
    }
}
