package com.bronx.ai.approval.controller;

import com.bronx.ai.approval.dto.ApprovalActionResponse;
import com.bronx.ai.approval.dto.ApprovalDecisionRequest;
import com.bronx.ai.approval.dto.ApprovalResponse;
import com.bronx.ai.approval.enums.ApprovalStatus;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;
import java.util.UUID;
import com.bronx.ai.approval.service.ApprovalApplicationService;

/**
 * Thin HTTP router for the tenant-isolated human-in-the-loop approval escalation queue.
 */
@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {

    private final ApprovalApplicationService approvalApplicationService;

    public ApprovalController(ApprovalApplicationService approvalApplicationService) {
        this.approvalApplicationService = Objects.requireNonNull(
                approvalApplicationService, "approvalApplicationService");
    }

    @GetMapping
    public Page<ApprovalResponse> listApprovals(
            @RequestParam(required = false) ApprovalStatus status,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        return approvalApplicationService.listApprovals(status, pageable);
    }

    @GetMapping("/{approvalId}")
    public ApprovalResponse getApproval(@PathVariable UUID approvalId) {
        return approvalApplicationService.getApproval(approvalId);
    }

    @PostMapping("/{approvalId}/approve")
    public ApprovalActionResponse approve(
            @PathVariable UUID approvalId,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest request
    ) {
        return approvalApplicationService.approve(approvalId, request);
    }

    @PostMapping("/{approvalId}/reject")
    public ApprovalActionResponse reject(
            @PathVariable UUID approvalId,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest request
    ) {
        return approvalApplicationService.reject(approvalId, request);
    }

    @PostMapping("/{approvalId}/cancel")
    public ApprovalActionResponse cancel(
            @PathVariable UUID approvalId,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest request
    ) {
        return approvalApplicationService.cancel(approvalId, request);
    }
}
