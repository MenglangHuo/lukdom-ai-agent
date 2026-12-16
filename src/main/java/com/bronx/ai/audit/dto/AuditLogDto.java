package com.bronx.ai.audit.dto;

import com.bronx.ai.audit.entity.AiAuditLog;
import com.bronx.ai.audit.enums.AuditOutcome;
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
        Instant createdAt,
        String traceId) {

    public AuditLogDto(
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
        this(
                id,
                companyId,
                actorUserId,
                runId,
                eventType,
                resourceType,
                resourceId,
                outcome,
                ipAddress,
                details,
                createdAt,
                null);
    }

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
                entity.getCreatedAt(),
                entity.getTraceId());
    }
}
