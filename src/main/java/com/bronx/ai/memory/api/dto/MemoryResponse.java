package com.bronx.ai.memory.api.dto;

import com.bronx.ai.memory.domain.AiMemory;
import com.bronx.ai.memory.domain.MemoryScope;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record MemoryResponse(
        UUID id,
        long companyId,
        Long userId,
        MemoryScope scope,
        String memoryKey,
        String content,
        BigDecimal confidence,
        Instant expiresAt,
        boolean active,
        Instant updatedAt
) {
    public static MemoryResponse from(AiMemory memory) {
        return new MemoryResponse(
                memory.getId(),
                memory.getCompanyId(),
                memory.getUserId(),
                memory.getScope(),
                memory.getMemoryKey(),
                memory.getContent(),
                memory.getConfidence(),
                memory.getExpiresAt(),
                memory.isActive(),
                memory.getUpdatedAt()
        );
    }
}
