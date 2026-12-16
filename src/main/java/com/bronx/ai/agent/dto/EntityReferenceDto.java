package com.bronx.ai.agent.dto;

/**
 * Clickable CRM resource reference extracted from verified tool executions for dashboard cards.
 */
public record EntityReferenceDto(
        String entityType,
        String entityId,
        String label,
        String dashboardPath,
        String toolName) {}
