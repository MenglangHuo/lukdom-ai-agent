package com.bronx.ai.conversation.dto;

import com.bronx.ai.conversation.entity.AiMessage;
import com.bronx.ai.conversation.enums.MessageRole;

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
