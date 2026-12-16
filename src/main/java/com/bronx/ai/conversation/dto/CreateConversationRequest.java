package com.bronx.ai.conversation.dto;

import jakarta.validation.constraints.Size;

public record CreateConversationRequest(
        @Size(max = 255, message = "title must not exceed 255 characters")
        String title
) {}
