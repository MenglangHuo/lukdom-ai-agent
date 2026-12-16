package com.bronx.ai.tools.service.crm;

import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.service.ToolAuthorizationService;
import com.bronx.ai.tools.annotation.CrmToolModule;
import com.bronx.ai.tools.annotation.TargetUserScoped;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.service.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import com.bronx.ai.tools.dto.CrmStructuredSearchRequest;
import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Spring AI read-only tools for inspecting the authenticated caller's own profile ({@code /v1/me})
 * and, strictly for company {@code SYSTEM_ADMIN}/{@code SUPER_ADMIN} roles, looking up employees
 * within the same tenant company ({@code /v1/users/search}, {@code /v1/users/{id}}).
 */
@Component
public class UserIdentityTools implements CrmToolModule {

    private static final String DOMAIN = "identity";

    private static final ToolDescriptor MY_PROFILE_DESC =
            new ToolDescriptor(
                    "getMyProfile",
                    DOMAIN,
                    "Get the authenticated caller's verified CRM user ID, profile, company, roles, and AI access scope",
                    ToolRiskLevel.READ_ONLY,
                    Set.of(ToolAuthorizationService.PERMISSION_AUTHENTICATED_SELF),
                    false);

    private static final ToolDescriptor SEARCH_COMPANY_USERS_DESC =
            new ToolDescriptor(
                    "searchCompanyUsers",
                    DOMAIN,
                    "Search employees/users inside the company (strictly requires SYSTEM_ADMIN or SUPER_ADMIN role)",
                    ToolRiskLevel.READ_ONLY,
                    Set.of(ToolAuthorizationService.PERMISSION_COMPANY_ADMIN, "USER:READ"),
                    false);

    private static final ToolDescriptor GET_USER_BY_ID_DESC =
            new ToolDescriptor(
                    "getUserById",
                    DOMAIN,
                    "Get user profile by positive numeric user ID (self only for personal users; any company user for SYSTEM_ADMIN/SUPER_ADMIN)",
                    ToolRiskLevel.READ_ONLY,
                    Set.of(ToolAuthorizationService.PERMISSION_AUTHENTICATED_SELF),
                    false);

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;
    private final JsonMapper jsonMapper;

    public UserIdentityTools(
            BronxCrmClient crmClient,
            ToolExecutionService executionService,
            JsonMapper jsonMapper) {
        this.crmClient = crmClient;
        this.executionService = executionService;
        this.jsonMapper = jsonMapper;
    }

    public record UserIdLookupRequest(@Positive long userId) implements TargetUserScoped {
        @Override
        public Long targetUserId() {
            return userId;
        }
    }

    @Tool(
            name = "getMyProfile",
            description =
                    "Get the current caller's verified user ID, display name, email, company details, roles, and whether they have personal-only or company-admin access.")
    public ToolResult<JsonNode> getMyProfile() {
        return executionService.execute(
                MY_PROFILE_DESC,
                null,
                null,
                () -> {
                    JsonNode profile = crmClient.get("/v1/me");
                    return enrichWithVerifiedScope(profile);
                });
    }

    @Tool(
            name = "searchCompanyUsers",
            description =
                    "Search users/employees within the current company by name, username, or email. Strictly restricted to SYSTEM_ADMIN / SUPER_ADMIN roles.")
    public ToolResult<JsonNode> searchCompanyUsers(
            @ToolParam(description = "Search term for username, display name, or email", required = false)
                    String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0", required = false) Integer page,
            @ToolParam(description = "Page size between 1 and 20, default 10", required = false)
                    Integer size) {
        int clampedSize = size == null ? 10 : Math.clamp(size, 1, 20);
        CrmStructuredSearchRequest request =
                CrmStructuredSearchRequest.ofSearch(searchTerm, page, clampedSize);
        return executionService.execute(
                SEARCH_COMPANY_USERS_DESC,
                request,
                null,
                () -> minimizeUserPagePayload(crmClient.post("/v1/users/search", request, null)));
    }

    @Tool(
            name = "getUserById",
            description =
                    "Retrieve a user's profile by positive numeric user ID. Regular users may only look up their own user ID; SYSTEM_ADMIN/SUPER_ADMIN may inspect employees in their company.")
    public ToolResult<JsonNode> getUserById(
            @ToolParam(description = "Positive numeric user ID") long userId) {
        UserIdLookupRequest req = new UserIdLookupRequest(userId);
        return executionService.execute(
                GET_USER_BY_ID_DESC,
                req,
                null,
                () -> {
                    boolean isAdmin = TenantContextHolder.isPresent()
                            && TenantContextHolder.get().isCompanyAdmin();
                    if (!isAdmin) {
                        return enrichWithVerifiedScope(crmClient.get("/v1/me"));
                    }
                    return minimizeUserNode(crmClient.get("/v1/users/" + req.userId()));
                });
    }

    private JsonNode enrichWithVerifiedScope(JsonNode profile) {
        if (!TenantContextHolder.isPresent()) {
            return profile;
        }
        TenantContext tenant = TenantContextHolder.get();
        ObjectNode wrapped =
                (profile instanceof ObjectNode obj) ? obj.deepCopy() : jsonMapper.createObjectNode();
        wrapped.remove("permissions");
        wrapped.remove("pinCode");
        wrapped.put("verifiedUserId", tenant.userId());
        wrapped.put("verifiedCompanyId", tenant.companyId());
        wrapped.put("companyAdmin", tenant.isCompanyAdmin());
        wrapped.put(
                "aiAccessScope",
                tenant.isCompanyAdmin() ? "COMPANY_ADMIN_OR_SYSTEM_ADMIN" : "PERSONAL_USER");
        return wrapped;
    }

    private JsonNode minimizeUserPagePayload(JsonNode raw) {
        if (raw == null || raw.isNull()) {
            return jsonMapper.nullNode();
        }
        if (raw.isArray()) {
            var arr = jsonMapper.createArrayNode();
            raw.forEach(item -> arr.add(minimizeUserNode(item)));
            return arr;
        }
        if (!raw.isObject()) {
            return raw;
        }
        ObjectNode out = jsonMapper.createObjectNode();
        if (raw.has("content") && raw.get("content").isArray()) {
            var arr = jsonMapper.createArrayNode();
            raw.get("content").forEach(item -> arr.add(minimizeUserNode(item)));
            out.set("content", arr);
        }
        copyIfPresent(raw, out, "number", "page", "size", "totalElements", "totalPages", "last");
        return out.isEmpty() ? raw : out;
    }

    private JsonNode minimizeUserNode(JsonNode user) {
        if (user == null || !user.isObject()) {
            return user;
        }
        ObjectNode slim = jsonMapper.createObjectNode();
        copyIfPresent(
                user,
                slim,
                "id",
                "username",
                "firstname",
                "lastname",
                "displayName",
                "email",
                "employeeCode",
                "position",
                "status",
                "companyId");
        copyNestedIdAndName(user, slim, "company");
        copyNestedIdAndName(user, slim, "department");
        if (user.has("roles") && user.get("roles").isArray()) {
            var rolesArr = jsonMapper.createArrayNode();
            for (JsonNode role : user.get("roles")) {
                if (role.isString()) {
                    rolesArr.add(role.asString());
                } else if (role.hasNonNull("name")) {
                    rolesArr.add(role.get("name").asString());
                } else if (role.hasNonNull("code")) {
                    rolesArr.add(role.get("code").asString());
                }
            }
            slim.set("roles", rolesArr);
        }
        return slim;
    }

    private void copyNestedIdAndName(JsonNode src, ObjectNode dst, String field) {
        if (!src.hasNonNull(field) || !src.get(field).isObject()) {
            return;
        }
        ObjectNode nestedOut = jsonMapper.createObjectNode();
        copyIfPresent(src.get(field), nestedOut, "id", "name");
        if (!nestedOut.isEmpty()) {
            dst.set(field, nestedOut);
        }
    }

    private static void copyIfPresent(JsonNode src, ObjectNode dst, String... fields) {
        for (String field : fields) {
            if (src.has(field) && !src.get(field).isNull()) {
                dst.set(field, src.get(field));
            }
        }
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(MY_PROFILE_DESC, SEARCH_COMPANY_USERS_DESC, GET_USER_BY_ID_DESC);
    }
}
