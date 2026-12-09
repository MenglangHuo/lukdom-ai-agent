package com.bronx.ai.agent.verification;

/**
 * Immutable result of verifying a single write tool execution against authoritative CRM state.
 */
public record VerificationOutcome(
        boolean verified,
        String verifiedResourceId,
        String reason,
        String evidenceJson) {

    public static VerificationOutcome verified(
            String verifiedResourceId, String reason, String evidenceJson) {
        return new VerificationOutcome(true, verifiedResourceId, reason, evidenceJson);
    }

    public static VerificationOutcome failed(String verifiedResourceId, String reason) {
        return new VerificationOutcome(false, verifiedResourceId, reason, null);
    }
}
