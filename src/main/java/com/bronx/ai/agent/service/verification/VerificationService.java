package com.bronx.ai.agent.service.verification;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Coordinates post-execution verification for every write tool invocation in an agent run.
 * External CRM read-after-write lookups run outside any open database transaction, and each tool
 * execution's verification status is persisted in a short dedicated transaction.
 */
@Service
public class VerificationService {

    private static final Logger log = LoggerFactory.getLogger(VerificationService.class);

    private final List<WriteToolVerifier> verifiers;
    private final AiToolExecutionRepository toolExecutionRepository;
    private final TransactionTemplate transactionTemplate;

    public VerificationService(
            List<WriteToolVerifier> verifiers,
            AiToolExecutionRepository toolExecutionRepository,
            TransactionTemplate transactionTemplate) {
        this.verifiers = List.copyOf(Objects.requireNonNull(verifiers, "verifiers"));
        this.toolExecutionRepository =
                Objects.requireNonNull(toolExecutionRepository, "toolExecutionRepository");
        this.transactionTemplate =
                Objects.requireNonNull(transactionTemplate, "transactionTemplate");
    }

    public RunVerificationSummary verifyRunWrites(
            long companyId, UUID runId, List<AiToolExecution> toolExecutions) {
        List<AiToolExecution> writeExecutions = toolExecutions.stream()
                .filter(exec -> exec.getRiskLevel() != ToolRiskLevel.READ_ONLY)
                .toList();

        if (writeExecutions.isEmpty()) {
            return new RunVerificationSummary(
                    AgentVerificationStatus.NOT_REQUIRED, true, List.of(), null);
        }

        List<VerificationOutcome> outcomes = new ArrayList<>();
        List<String> failureReasons = new ArrayList<>();

        for (AiToolExecution execution : writeExecutions) {
            if (execution.getStatus() != AiToolExecution.ExecutionStatus.SUCCESS) {
                String reason =
                        "Write tool '"
                                + execution.getToolName()
                                + "' did not succeed (status="
                                + execution.getStatus()
                                + ")";
                persistToolVerificationStatus(
                        companyId,
                        execution.getId(),
                        AiToolExecution.VerificationStatus.FAILED);
                outcomes.add(VerificationOutcome.failed(null, reason));
                failureReasons.add(reason);
                continue;
            }

            WriteToolVerifier verifier = findVerifier(execution.getToolName());
            VerificationOutcome outcome =
                    verifier != null
                            ? verifier.verify(companyId, execution)
                            : VerificationOutcome.failed(
                                    null,
                                    "No WriteToolVerifier registered for write tool '"
                                            + execution.getToolName()
                                            + "'");

            persistToolVerificationStatus(
                    companyId,
                    execution.getId(),
                    outcome.verified()
                            ? AiToolExecution.VerificationStatus.VERIFIED
                            : AiToolExecution.VerificationStatus.FAILED);

            outcomes.add(outcome);
            if (!outcome.verified()) {
                failureReasons.add(outcome.reason());
                log.atWarn()
                        .addKeyValue("companyId", companyId)
                        .addKeyValue("runId", runId)
                        .addKeyValue("toolName", execution.getToolName())
                        .addKeyValue("reason", outcome.reason())
                        .log("Write tool verification failed");
            }
        }

        if (failureReasons.isEmpty()) {
            return new RunVerificationSummary(
                    AgentVerificationStatus.VERIFIED, true, List.copyOf(outcomes), null);
        }

        return new RunVerificationSummary(
                AgentVerificationStatus.FAILED,
                false,
                List.copyOf(outcomes),
                String.join("; ", failureReasons));
    }

    private WriteToolVerifier findVerifier(String toolName) {
        return verifiers.stream().filter(v -> v.supports(toolName)).findFirst().orElse(null);
    }

    private void persistToolVerificationStatus(
            long companyId, UUID executionId, AiToolExecution.VerificationStatus status) {
        transactionTemplate.executeWithoutResult(
                tx ->
                        toolExecutionRepository
                                .findByIdAndCompanyId(executionId, companyId)
                                .ifPresent(
                                        entity -> {
                                            entity.setVerificationStatus(status);
                                            toolExecutionRepository.save(entity);
                                        }));
    }

    public record RunVerificationSummary(
            AgentVerificationStatus runStatus,
            boolean allVerified,
            List<VerificationOutcome> outcomes,
            String failureReason) {}
}
