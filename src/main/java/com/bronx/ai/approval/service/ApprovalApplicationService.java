package com.bronx.ai.approval.service;

import com.bronx.ai.approval.dto.ApprovalActionResponse;
import com.bronx.ai.approval.dto.ApprovalDecisionRequest;
import com.bronx.ai.approval.dto.ApprovalResponse;
import com.bronx.ai.approval.enums.ApprovalStatus;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;
import com.bronx.ai.approval.controller.ApprovalController;

/**
 * Application facade backing {@link ApprovalController}.
 */
@Service
public class ApprovalApplicationService {

    private final ApprovalService approvalService;

    public ApprovalApplicationService(ApprovalService approvalService) {
        this.approvalService = Objects.requireNonNull(approvalService, "approvalService");
    }

    @Transactional(readOnly = true)
    public Page<ApprovalResponse> listApprovals(ApprovalStatus status, Pageable pageable) {
        long companyId = TenantContextHolder.get().companyId();
        return approvalService.listApprovals(companyId, status, pageable)
                .map(ApprovalResponse::from);
    }

    @Transactional(readOnly = true)
    public ApprovalResponse getApproval(UUID approvalId) {
        long companyId = TenantContextHolder.get().companyId();
        return ApprovalResponse.from(approvalService.getApproval(approvalId, companyId));
    }

    public ApprovalActionResponse approve(UUID approvalId, ApprovalDecisionRequest request) {
        TenantContext caller = TenantContextHolder.get();
        String reason = request != null ? request.reason() : null;
        return toActionResponse(approvalService.approve(approvalId, caller, reason));
    }

    public ApprovalActionResponse reject(UUID approvalId, ApprovalDecisionRequest request) {
        TenantContext caller = TenantContextHolder.get();
        String reason = request != null ? request.reason() : null;
        return toActionResponse(approvalService.reject(approvalId, caller, reason));
    }

    public ApprovalActionResponse cancel(UUID approvalId, ApprovalDecisionRequest request) {
        TenantContext caller = TenantContextHolder.get();
        String reason = request != null ? request.reason() : null;
        return toActionResponse(approvalService.cancel(approvalId, caller, reason));
    }

    private static ApprovalActionResponse toActionResponse(ApprovalService.ApprovalDecisionResult result) {
        return new ApprovalActionResponse(
                ApprovalResponse.from(result.approval()),
                result.run().getId(),
                result.run().getState(),
                result.run().getVerificationStatus(),
                result.run().getErrorMessage());
    }
}
