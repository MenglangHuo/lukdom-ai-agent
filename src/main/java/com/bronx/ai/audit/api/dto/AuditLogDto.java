package com.bronx.ai.audit.api.dto;

import com.bronx.ai.audit.AiAuditLog;
import com.bronx.ai.audit.AuditOutcome;
import java.time.Instant;
import java.util.UUID;

public record AuditLogDto(
        UUID id,
        long companyId,
        Long actorUserId,
        UUID runId,
        String eventType,
        String resourceType,
        String resourceId,
        AuditOutcome outcome,
        String ipAddress,
        String details,
        Instant createdAt) {

    public static AuditLogDto fromEntity(AiAuditLog entity) {
        return new AuditLogDto(
                entity.getId(),
                entity.getCompanyId(),
                entity.getActorUserId(),
                entity.getRunId(),
                entity.getEventType(),
                entity.getResourceType(),
                entity.getResourceId(),
                entity.getOutcome(),
                entity.getIpAddress(),
                entity.getDetails(),
                entity.getCreatedAt());
    }
}
