package com.bronx.ai.agent.job;

import com.bronx.ai.agent.service.AgentRecoveryService;
import java.util.Objects;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled sweeper that detects stale non-terminal agent runs ({@code PLANNING},
 * {@code EXECUTING}, {@code VERIFYING}) past {@code recoveryStaleSeconds} and resumes them
 * safely under distributed run-lock fencing without touching {@code WAITING_APPROVAL} runs.
 */
@Component
public class StaleRunRecoveryJob {

    private static final int DEFAULT_BATCH_SIZE = 20;

    private final AgentRecoveryService recoveryService;

    public StaleRunRecoveryJob(AgentRecoveryService recoveryService) {
        this.recoveryService = Objects.requireNonNull(recoveryService, "recoveryService");
    }

    @Scheduled(fixedDelayString = "${bronx.ai.agent.recovery-sweep-ms:60000}")
    public void sweepStaleRuns() {
        recoveryService.recoverStaleRunsBatch(DEFAULT_BATCH_SIZE);
    }
}
