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

class UserIdentityToolsTest {

    private BronxCrmClient crmClient;
    private AuditLogService auditLogService;
    private ToolAuthorizationService authorizationService;
    private UserIdentityTools userIdentityTools;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        auditLogService = mock(AuditLogService.class);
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

        userIdentityTools = new UserIdentityTools(crmClient, executionService, jsonMapper);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    void personalUserGetsOwnProfileWithPersonalScopeAndCanReadOwnUserId() throws Exception {
        TenantContextHolder.set(new TenantContext(101L, 5L, "rep@acme.test", Set.of("ROLE_USER")));
        when(crmClient.get("/v1/me"))
                .thenReturn(jsonMapper.readTree("{\"id\":5,\"username\":\"sales_rep\",\"companyId\":101}"));

        ToolResult<JsonNode> meResult = userIdentityTools.getMyProfile();
        assertThat(meResult).isInstanceOf(ToolResult.Success.class);
        JsonNode data = ((ToolResult.Success<JsonNode>) meResult).data();
        assertThat(data.get("verifiedUserId").asLong()).isEqualTo(5L);
        assertThat(data.get("companyAdmin").asBoolean()).isFalse();
        assertThat(data.get("aiAccessScope").asString()).isEqualTo("PERSONAL_USER");

        ToolResult<JsonNode> selfLookup = userIdentityTools.getUserById(5L);
        assertThat(selfLookup).isInstanceOf(ToolResult.Success.class);
        verify(crmClient, never()).get("/v1/users/5");
    }

    @Test
    void personalUserIsDeniedFromEnumeratingCompanyUsersOrViewingAnotherUser() {
        TenantContextHolder.set(
                new TenantContext(101L, 5L, "rep@acme.test", Set.of("ROLE_USER", "USER:READ")));

        ToolResult<JsonNode> searchResult = userIdentityTools.searchCompanyUsers("john", 0, 10);
        assertThat(searchResult).isInstanceOf(ToolResult.Unauthorized.class);
        verify(crmClient, never()).post(eq("/v1/users/search"), any(), isNull());

        ToolResult<JsonNode> otherUserResult = userIdentityTools.getUserById(99L);
        assertThat(otherUserResult).isInstanceOf(ToolResult.Unauthorized.class);
        assertThat(((ToolResult.Unauthorized<JsonNode>) otherUserResult).message())
                .contains("SYSTEM_ADMIN or SUPER_ADMIN");
        verify(crmClient, never()).get("/v1/users/99");
    }

    @Test
    void superAdminCanSearchCompanyUsersAndInspectEmployeeById() throws Exception {
        TenantContextHolder.set(
                new TenantContext(101L, 1L, "owner@acme.test", Set.of("ROLE_SUPER_ADMIN")));
        when(crmClient.post(eq("/v1/users/search"), any(), isNull()))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"content\":[{\"id\":42,\"username\":\"john\",\"email\":\"john@acme.test\",\"pinCode\":\"1234\",\"permissions\":[{\"id\":1,\"resource\":\"ORDER\"}],\"groups\":[{\"id\":9}],\"roles\":[{\"id\":2,\"name\":\"ROLE_USER\"}]}],\"totalElements\":1,\"size\":20}"));
        when(crmClient.get("/v1/users/42"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":42,\"username\":\"john\",\"pinCode\":\"9999\",\"permissions\":[{\"id\":1}]}"));

        ToolResult<JsonNode> searchResult = userIdentityTools.searchCompanyUsers("john", 0, 50);
        assertThat(searchResult).isInstanceOf(ToolResult.Success.class);
        ArgumentCaptor<CrmStructuredSearchRequest> captor =
                ArgumentCaptor.forClass(CrmStructuredSearchRequest.class);
        verify(crmClient).post(eq("/v1/users/search"), captor.capture(), isNull());
        assertThat(captor.getValue().search()).isEqualTo("john");
        assertThat(captor.getValue().size()).isEqualTo(20);

        JsonNode pageData = ((ToolResult.Success<JsonNode>) searchResult).data();
        JsonNode userItem = pageData.get("content").get(0);
        assertThat(userItem.get("id").asLong()).isEqualTo(42L);
        assertThat(userItem.get("username").asString()).isEqualTo("john");
        assertThat(userItem.get("roles").get(0).asString()).isEqualTo("ROLE_USER");
        assertThat(userItem.has("permissions")).isFalse();
        assertThat(userItem.has("groups")).isFalse();
        assertThat(userItem.has("pinCode")).isFalse();

        ToolResult<JsonNode> userResult = userIdentityTools.getUserById(42L);
        assertThat(userResult).isInstanceOf(ToolResult.Success.class);
        JsonNode singleUser = ((ToolResult.Success<JsonNode>) userResult).data();
        assertThat(singleUser.has("permissions")).isFalse();
        assertThat(singleUser.has("pinCode")).isFalse();
        verify(crmClient).get("/v1/users/42");
    }
}
