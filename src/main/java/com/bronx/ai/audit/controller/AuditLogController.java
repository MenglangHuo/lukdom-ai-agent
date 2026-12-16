package com.bronx.ai.audit.controller;

import com.bronx.ai.audit.dto.AuditLogDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.bronx.ai.audit.service.AuditLogApplicationService;

/**
 * Thin REST controller exposing tenant-scoped security audit logs for admins.
 */
@RestController
@RequestMapping("/api/v1/audit-logs")
public class AuditLogController {

    private final AuditLogApplicationService auditLogApplicationService;

    public AuditLogController(AuditLogApplicationService auditLogApplicationService) {
        this.auditLogApplicationService = auditLogApplicationService;
    }

    @GetMapping
    public ResponseEntity<Page<AuditLogDto>> list(
            @RequestParam(required = false) String eventType,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(auditLogApplicationService.listAuditLogs(eventType, pageable));
    }
}
