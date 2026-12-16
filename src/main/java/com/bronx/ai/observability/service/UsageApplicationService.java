package com.bronx.ai.observability.service;

import com.bronx.ai.observability.dto.UsageRecordDto;
import com.bronx.ai.security.context.TenantContextHolder;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import com.bronx.ai.observability.controller.UsageController;

/**
 * Application orchestration service backing {@link UsageController}, exposing tenant-scoped
 * AI token/cost usage records for the authenticated company.
 */
@Service
public class UsageApplicationService {

    private final UsageTrackingService usageTrackingService;

    public UsageApplicationService(UsageTrackingService usageTrackingService) {
        this.usageTrackingService =
                Objects.requireNonNull(usageTrackingService, "usageTrackingService");
    }

    public Page<UsageRecordDto> listCurrentCompanyUsage(Pageable pageable) {
        long companyId = TenantContextHolder.get().companyId();
        return usageTrackingService.listForCompany(companyId, pageable).map(UsageRecordDto::fromEntity);
    }
}
