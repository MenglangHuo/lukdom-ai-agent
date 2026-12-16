package com.bronx.ai.approval.job;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Objects;
import com.bronx.ai.approval.service.ApprovalService;

/**
 * Scheduled sweeper transitioning overdue {@code PENDING} approvals to {@code EXPIRED}
 * and closing waiting runs cleanly.
 */
@Component
public class ApprovalExpirationJob {

    private final ApprovalService approvalService;

    public ApprovalExpirationJob(ApprovalService approvalService) {
        this.approvalService = Objects.requireNonNull(approvalService, "approvalService");
    }

    @Scheduled(fixedDelayString = "${bronx.ai.approval.expiration-sweep-ms:60000}")
    public void sweepExpiredApprovals() {
        approvalService.expireOverdueApprovals();
    }
}
