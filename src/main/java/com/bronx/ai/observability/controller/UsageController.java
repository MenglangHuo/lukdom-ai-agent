package com.bronx.ai.observability.controller;

import com.bronx.ai.observability.dto.UsageRecordDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.bronx.ai.observability.service.UsageApplicationService;

/**
 * Thin REST controller exposing tenant-scoped LLM token usage and cost records.
 */
@RestController
@RequestMapping("/api/v1/usage")
public class UsageController {

    private final UsageApplicationService usageApplicationService;

    public UsageController(UsageApplicationService usageApplicationService) {
        this.usageApplicationService = usageApplicationService;
    }

    @GetMapping
    public ResponseEntity<Page<UsageRecordDto>> list(@PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(usageApplicationService.listCurrentCompanyUsage(pageable));
    }
}
