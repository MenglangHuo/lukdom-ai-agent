package com.bronx.ai.observability.api;

import com.bronx.ai.observability.UsageTrackingService;
import com.bronx.ai.observability.api.dto.UsageRecordDto;
import com.bronx.ai.security.TenantContextHolder;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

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
