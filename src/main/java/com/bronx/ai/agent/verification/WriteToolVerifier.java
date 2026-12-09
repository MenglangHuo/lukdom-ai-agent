package com.bronx.ai.agent.verification;

import com.bronx.ai.tools.audit.AiToolExecution;

/**
 * Strategy interface for read-after-write verification of a specific CRM write tool.
 */
public interface WriteToolVerifier {

    boolean supports(String toolName);

    VerificationOutcome verify(long companyId, AiToolExecution execution);
}
