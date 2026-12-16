package com.bronx.ai.tools.service.crm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.service.ToolAuthorizationService;
import com.bronx.ai.tools.annotation.TargetUserScoped;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.service.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import com.bronx.ai.tools.dto.CrmStructuredSearchRequest;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OrderToolsPersonalScopeTest {

    private BronxCrmClient crmClient;
    private ToolAuthorizationService authorizationService;
    private OrderTools orderTools;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        authorizationService = new ToolAuthorizationService(auditLogService);
        ToolExecutionService executionService = mock(ToolExecutionService.class);
        jsonMapper = JsonMapper.builder().build();

        when(executionService.execute(any(ToolDescriptor.class), any(), isNull(), any()))
                .thenAnswer(
                        inv -> {
                            ToolDescriptor desc = inv.getArgument(0);
                            Object args = inv.getArgument(1);
                            @SuppressWarnings("unchecked")
                            Supplier<JsonNode> supplier = inv.getArgument(3);
                            TenantContext tenant = TenantContextHolder.get();
                            ToolAuthorizationService.AuthorizationDecision decision =
                                    authorizationService.authorizeTool(
                                            tenant,
                                            desc.toolName(),
                                            desc.domain(),
                                            desc.riskLevel().name(),
                                            desc.requiredPermissions(),
                                            null);
                            if (!decision.allowed()) {
                                return new ToolResult.Unauthorized<>(decision.reason(), "exec-denied");
                            }
                            if (args instanceof TargetUserScoped scoped) {
                                ToolAuthorizationService.AuthorizationDecision targetDecision =
                                        authorizationService.authorizeTargetUserAccess(
                                                tenant,
                                                desc.toolName(),
                                                desc.domain(),
                                                desc.riskLevel().name(),
                                                scoped.targetUserId(),
                                                null);
                                if (!targetDecision.allowed()) {
                                    return new ToolResult.Unauthorized<>(
                                            targetDecision.reason(), "exec-cross-denied");
                                }
                            }
                            return new ToolResult.Success<>(supplier.get(), "exec-1");
                        });

        orderTools = new OrderTools(crmClient, executionService);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    void personalUserGetMyOrdersFiltersByOwnSalespersonIdAndStatus() throws Exception {
        TenantContextHolder.set(
                new TenantContext(101L, 5L, "rep@acme.test", Set.of("ROLE_USER", "ORDER:READ")));
        when(crmClient.post(eq("/v1/orders/search"), any(), isNull()))
                .thenReturn(jsonMapper.readTree("{\"content\":[{\"id\":1001,\"salespersonId\":5}]}"));

        ToolResult<JsonNode> result = orderTools.getMyOrders("completed", null, null, 0, 10);

        assertThat(result).isInstanceOf(ToolResult.Success.class);
        ArgumentCaptor<CrmStructuredSearchRequest> captor =
                ArgumentCaptor.forClass(CrmStructuredSearchRequest.class);
        verify(crmClient).post(eq("/v1/orders/search"), captor.capture(), isNull());
        assertThat(captor.getValue().filterGroup()).isNotNull();
        assertThat(captor.getValue().filterGroup().criteria())
                .extracting(
                        CrmStructuredSearchRequest.FilterCriterion::field,
                        CrmStructuredSearchRequest.FilterCriterion::operator,
                        CrmStructuredSearchRequest.FilterCriterion::value)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("salespersonId", "EQUAL", 5L),
                        org.assertj.core.groups.Tuple.tuple("status", "EQUAL", "COMPLETED"));
    }

    @Test
    void personalUserIsDeniedFromQueryingAnotherSalespersonsOrders() {
        TenantContextHolder.set(
                new TenantContext(101L, 5L, "rep@acme.test", Set.of("ROLE_USER", "ORDER:READ")));

        ToolResult<JsonNode> result = orderTools.getMyOrders(null, null, 99L, 0, 10);

        assertThat(result).isInstanceOf(ToolResult.Unauthorized.class);
        verify(crmClient, never()).post(eq("/v1/orders/search"), any(), isNull());
    }

    @Test
    void systemAdminCanFilterOrdersForSpecificEmployeeInCompany() throws Exception {
        TenantContextHolder.set(
                new TenantContext(101L, 1L, "sysadmin@acme.test", Set.of("ROLE_SYSTEM_ADMIN")));
        when(crmClient.post(eq("/v1/orders/search"), any(), isNull()))
                .thenReturn(jsonMapper.readTree("{\"content\":[{\"id\":2002,\"salespersonId\":42}]}"));

        ToolResult<JsonNode> result = orderTools.getMyOrders(null, "laptop", 42L, 0, 10);

        assertThat(result).isInstanceOf(ToolResult.Success.class);
        ArgumentCaptor<CrmStructuredSearchRequest> captor =
                ArgumentCaptor.forClass(CrmStructuredSearchRequest.class);
        verify(crmClient).post(eq("/v1/orders/search"), captor.capture(), isNull());
        assertThat(captor.getValue().search()).isEqualTo("laptop");
        assertThat(captor.getValue().filterGroup().criteria())
                .extracting(
                        CrmStructuredSearchRequest.FilterCriterion::field,
                        CrmStructuredSearchRequest.FilterCriterion::value)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("salespersonId", 42L));
    }
}
