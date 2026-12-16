package com.bronx.ai.tools.service.crm;

import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.tools.annotation.CrmToolModule;
import com.bronx.ai.tools.annotation.TargetUserScoped;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.service.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import jakarta.validation.constraints.Positive;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Spring AI read-only tools for Bronx CRM financial KPIs and dashboard reports ({@code /v1/reports/*}).
 *
 * <p>Personal (non-admin) callers are strictly scoped to their own verified {@code userId};
 * company {@code SYSTEM_ADMIN} / {@code SUPER_ADMIN} callers can view company-wide totals
 * ({@code targetUserId = null}) or filter by a specific employee within their company.</p>
 */
@Component
public class ReportTools implements CrmToolModule {

    private static final String DOMAIN = "report";
    private static final DateTimeFormatter CRM_DT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private static final ToolDescriptor DASHBOARD_DESC =
            new ToolDescriptor(
                    "getDashboardSummary",
                    DOMAIN,
                    "Get revenue, gross sales, profit, total orders, total invoices, unpaid total, and low-stock KPIs (scoped to self for personal users, or company-wide / per-user for SYSTEM_ADMIN/SUPER_ADMIN)",
                    ToolRiskLevel.READ_ONLY,
                    Set.of("REPORT:READ"),
                    false);

    private static final ToolDescriptor INCOME_DESC =
            new ToolDescriptor(
                    "getIncomeComparison",
                    DOMAIN,
                    "Compare income across today, yesterday, week, and month from Bronx CRM reports (scoped to self for personal users, or company-wide / per-user for SYSTEM_ADMIN/SUPER_ADMIN)",
                    ToolRiskLevel.READ_ONLY,
                    Set.of("REPORT:READ"),
                    false);

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public ReportTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record DashboardFilterPayload(
            String startDate,
            String endDate,
            @Positive Long userId) implements TargetUserScoped {
        @Override
        public Long targetUserId() {
            return userId;
        }
    }

    public record IncomeComparisonQuery(@Positive Long userId) implements TargetUserScoped {
        @Override
        public Long targetUserId() {
            return userId;
        }
    }

    public ToolResult<JsonNode> getDashboardSummary(String startDate, String endDate) {
        return getDashboardSummary(startDate, endDate, null);
    }

    @Tool(
            name = "getDashboardSummary",
            description =
                    "Get revenue (netRevenue, grossSales, grossProfit), totalOrders, totalInvoices, totalUnpaid, lowStockCount, and top products for a date range. Automatically scopes to the caller's own metrics for personal users, or company-wide (or specific employee via targetUserId) for SYSTEM_ADMIN / SUPER_ADMIN.")
    public ToolResult<JsonNode> getDashboardSummary(
            @ToolParam(
                            description =
                                    "Optional start timestamp formatted yyyy-MM-dd'T'HH:mm:ss (defaults to start of today UTC)",
                            required = false)
                    String startDate,
            @ToolParam(
                            description =
                                    "Optional end timestamp formatted yyyy-MM-dd'T'HH:mm:ss (defaults to end of today UTC)",
                            required = false)
                    String endDate,
            @ToolParam(
                            description =
                                    "Optional positive employee userId filter. Personal users may omit (defaults to self); SYSTEM_ADMIN/SUPER_ADMIN may omit for company-wide KPIs or pass an employee ID.",
                            required = false)
                    Long targetUserId) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String resolvedStart =
                (startDate != null && !startDate.isBlank())
                        ? startDate.strip()
                        : CRM_DT_FORMAT.format(LocalDateTime.of(today, LocalTime.MIN));
        String resolvedEnd =
                (endDate != null && !endDate.isBlank())
                        ? endDate.strip()
                        : CRM_DT_FORMAT.format(LocalDateTime.of(today, LocalTime.of(23, 59, 59)));

        Long effectiveUserId = resolveEffectiveUserId(targetUserId);
        DashboardFilterPayload payload =
                new DashboardFilterPayload(resolvedStart, resolvedEnd, effectiveUserId);
        return executionService.execute(
                DASHBOARD_DESC,
                payload,
                null,
                () -> crmClient.post("/v1/reports/dashboard", payload, null));
    }

    public ToolResult<JsonNode> getIncomeComparison() {
        return getIncomeComparison(null);
    }

    @Tool(
            name = "getIncomeComparison",
            description =
                    "Get revenue and income comparison metrics (today vs prior periods) from Bronx CRM. Automatically scopes to the caller for personal users, or company-wide / specific employee via targetUserId for SYSTEM_ADMIN / SUPER_ADMIN.")
    public ToolResult<JsonNode> getIncomeComparison(
            @ToolParam(
                            description =
                                    "Optional positive employee userId filter (company SYSTEM_ADMIN/SUPER_ADMIN only for other users; personal users automatically see self)",
                            required = false)
                    Long targetUserId) {
        Long effectiveUserId = resolveEffectiveUserId(targetUserId);
        IncomeComparisonQuery query =
                effectiveUserId != null ? new IncomeComparisonQuery(effectiveUserId) : null;
        String path =
                effectiveUserId != null
                        ? "/v1/reports/income-comparison?userId=" + effectiveUserId
                        : "/v1/reports/income-comparison";
        return executionService.execute(
                INCOME_DESC, query, null, () -> crmClient.get(path));
    }

    private static Long resolveEffectiveUserId(Long requestedTargetUserId) {
        if (!TenantContextHolder.isPresent()) {
            return requestedTargetUserId;
        }
        if (requestedTargetUserId != null) {
            return requestedTargetUserId;
        }
        TenantContext tenant = TenantContextHolder.get();
        return tenant.isCompanyAdmin() ? null : tenant.userId();
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(DASHBOARD_DESC, INCOME_DESC);
    }
}
