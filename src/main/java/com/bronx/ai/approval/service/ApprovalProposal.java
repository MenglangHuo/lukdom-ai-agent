package com.bronx.ai.approval.service;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * Typed payload persisted in {@code ai_approvals.proposed_payload} (JSONB) capturing the
 * exact proposed CRM tool invocation, method-call wrapper, and risk/confidence rationale.
 */
public record ApprovalProposal(
        String toolName,
        String domain,
        String idempotencyKey,
        JsonNode args,
        JsonNode methodCallPayload,
        double riskScore,
        Double confidenceScore,
        List<String> reasons
) {}
