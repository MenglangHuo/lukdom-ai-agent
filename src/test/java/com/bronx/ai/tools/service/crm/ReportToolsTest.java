package com.bronx.ai.tools.service.crm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.service.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ReportToolsTest {

    private BronxCrmClient crmClient;
    private ReportTools reportTools;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        ToolExecutionService executionService = mock(ToolExecutionService.class);
        jsonMapper = JsonMapper.builder().build();
        when(executionService.execute(
                        any(ToolDescriptor.class),
                        any(),
                        isNull(),
                        any()))
                .thenAnswer(
                        inv -> {
                            @SuppressWarnings("unchecked")
                            Supplier<JsonNode> supplier = inv.getArgument(3);
                            return new ToolResult.Success<>(supplier.get(), "exec-1");
                        });
        reportTools = new ReportTools(crmClient, executionService);
    }

    @Test
    void getDashboardSummaryDefaultsToTodayRangeAndCallsCrmDashboardEndpoint() throws Exception {
        when(crmClient.post(eq("/v1/reports/dashboard"), any(), isNull()))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"totalOrders\":12,\"totalInvoices\":9,\"netRevenue\":4250.50,\"lowStockCount\":3}"));

        ToolResult<JsonNode> result = reportTools.getDashboardSummary(null, null);

        assertThat(result).isInstanceOf(ToolResult.Success.class);
        JsonNode data = ((ToolResult.Success<JsonNode>) result).data();
        assertThat(data.get("totalInvoices").asInt()).isEqualTo(9);
        assertThat(data.get("netRevenue").asDouble()).isEqualTo(4250.50);
    }

    @Test
    void getIncomeComparisonCallsCrmIncomeComparisonEndpoint() throws Exception {
        when(crmClient.get("/v1/reports/income-comparison"))
                .thenReturn(jsonMapper.readTree("{\"todayIncome\":1200.00}"));

        ToolResult<JsonNode> result = reportTools.getIncomeComparison();

        assertThat(result).isInstanceOf(ToolResult.Success.class);
        assertThat(reportTools.descriptors()).hasSize(2);
    }

    @Test
    void scopesDashboardAndIncomeComparisonToOwnUserIdForPersonalUser() throws Exception {
        com.bronx.ai.security.context.TenantContextHolder.set(
                new com.bronx.ai.security.dto.TenantContext(
                        101L, 5L, "rep@acme.test", java.util.Set.of("ROLE_USER", "REPORT:READ")));
        try {
            when(crmClient.post(eq("/v1/reports/dashboard"), any(), isNull()))
                    .thenReturn(jsonMapper.readTree("{\"totalOrders\":2}"));
            when(crmClient.get("/v1/reports/income-comparison?userId=5"))
                    .thenReturn(jsonMapper.readTree("{\"todayIncome\":300.00}"));

            ToolResult<JsonNode> dashResult = reportTools.getDashboardSummary(null, null, null);
            assertThat(dashResult).isInstanceOf(ToolResult.Success.class);
            org.mockito.ArgumentCaptor<ReportTools.DashboardFilterPayload> payloadCaptor =
                    org.mockito.ArgumentCaptor.forClass(ReportTools.DashboardFilterPayload.class);
            org.mockito.Mockito.verify(crmClient)
                    .post(eq("/v1/reports/dashboard"), payloadCaptor.capture(), isNull());
            assertThat(payloadCaptor.getValue().userId()).isEqualTo(5L);

            ToolResult<JsonNode> incResult = reportTools.getIncomeComparison(null);
            assertThat(incResult).isInstanceOf(ToolResult.Success.class);
            org.mockito.Mockito.verify(crmClient).get("/v1/reports/income-comparison?userId=5");
        } finally {
            com.bronx.ai.security.context.TenantContextHolder.clear();
        }
    }

    @Test
    void allowsCompanyWideOrEmployeeTargetForSuperAdmin() throws Exception {
        com.bronx.ai.security.context.TenantContextHolder.set(
                new com.bronx.ai.security.dto.TenantContext(
                        101L, 1L, "owner@acme.test", java.util.Set.of("ROLE_SUPER_ADMIN")));
        try {
            when(crmClient.post(eq("/v1/reports/dashboard"), any(), isNull()))
                    .thenReturn(jsonMapper.readTree("{\"totalOrders\":25}"));

            reportTools.getDashboardSummary(null, null, null);
            reportTools.getDashboardSummary(null, null, 42L);

            org.mockito.ArgumentCaptor<ReportTools.DashboardFilterPayload> payloadCaptor =
                    org.mockito.ArgumentCaptor.forClass(ReportTools.DashboardFilterPayload.class);
            org.mockito.Mockito.verify(crmClient, org.mockito.Mockito.times(2))
                    .post(eq("/v1/reports/dashboard"), payloadCaptor.capture(), isNull());
            assertThat(payloadCaptor.getAllValues().get(0).userId()).isNull();
            assertThat(payloadCaptor.getAllValues().get(1).userId()).isEqualTo(42L);
        } finally {
            com.bronx.ai.security.context.TenantContextHolder.clear();
        }
    }
}
