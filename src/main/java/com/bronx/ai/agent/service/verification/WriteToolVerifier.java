package com.bronx.ai.agent.service.verification;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.tools.entity.AiToolExecution;

/**
 * Strategy interface for read-after-write verification of a specific CRM write tool.
 */
public interface WriteToolVerifier {

    boolean supports(String toolName);

    VerificationOutcome verify(long companyId, AiToolExecution execution);
}
