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
import com.bronx.ai.tools.dto.CrmStructuredSearchRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Spring AI tools for searching, inspecting, creating, and updating sales orders in Bronx CRM ({@code /v1/orders}).
 */
@Component
public class OrderTools implements CrmToolModule {

    private static final String DOMAIN = "order";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchOrders", DOMAIN, "Search company sales orders",
            ToolRiskLevel.READ_ONLY, Set.of("ORDER:READ"), false
    );
    private static final ToolDescriptor MY_ORDERS_DESC = new ToolDescriptor(
            "getMyOrders", DOMAIN,
            "List sales orders attributed to the caller (or a specific employee for SYSTEM_ADMIN/SUPER_ADMIN)",
            ToolRiskLevel.READ_ONLY, Set.of("ORDER:READ"), false
    );
    private static final ToolDescriptor GET_BY_ID_DESC = new ToolDescriptor(
            "getOrderById", DOMAIN, "Retrieve order details by numeric order ID",
            ToolRiskLevel.READ_ONLY, Set.of("ORDER:READ"), false
    );
    private static final ToolDescriptor GET_BY_NUMBER_DESC = new ToolDescriptor(
            "getOrderByNumber", DOMAIN, "Retrieve order details by order number",
            ToolRiskLevel.READ_ONLY, Set.of("ORDER:READ"), false
    );
    private static final ToolDescriptor CREATE_DESC = new ToolDescriptor(
            "createDraftOrder", DOMAIN, "Create a new DRAFT sales order with explicit Idempotency-Key",
            ToolRiskLevel.HIGH_RISK_WRITE, Set.of("ORDER:CREATE"), true
    );
    private static final ToolDescriptor UPDATE_STATUS_DESC = new ToolDescriptor(
            "updateOrderStatus", DOMAIN,
            "Transition sales order status (DRAFT, POSTED, APPROVED, COMPLETED, REFUNDED, VOID)",
            ToolRiskLevel.HIGH_RISK_WRITE, Set.of("ORDER:UPDATE"), true
    );

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public OrderTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record OrderIdRequest(@Positive long orderId) {}

    public record OrderNumberRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "invalid orderNumber format")
            String orderNumber
    ) {}

    public record ScopedOrderSearchInput(
            @Positive Long targetUserId,
            @Valid CrmStructuredSearchRequest searchRequest
    ) implements TargetUserScoped {}

    public record OrderLineItemInput(
            @Positive long variantId,
            @Positive int quantity
    ) {}

    public record CreateOrderInput(
            @Positive long customerId,
            @Positive Long warehouseId,
            @NotEmpty List<@Valid OrderLineItemInput> items,
            String notes
    ) {}

    public record UpdateOrderStatusInput(
            @Positive long orderId,
            @NotBlank
            @Pattern(
                    regexp = "^(DRAFT|POSTED|APPROVED|COMPLETED|REFUNDED|VOID)$",
                    message = "status must be one of DRAFT, POSTED, APPROVED, COMPLETED, REFUNDED, VOID")
            String status,
            @Pattern(
                    regexp = "^(PENDING|PAID|PARTIALLY_PAID|REFUNDED|FAILED)$",
                    message = "invalid paymentStatus")
            String paymentStatus,
            @Size(max = 1000) String cancellationReason,
            @Size(max = 2000) String reason
    ) {}

    private record UpdateOrderStatusBody(
            String status,
            String paymentStatus,
            String cancellationReason,
            String reason
    ) {}

    @Tool(name = "searchOrders", description = "Search sales orders in the company by keyword or customer.")
    public ToolResult<JsonNode> searchOrders(
            @ToolParam(description = "Search term") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0", required = false) Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10", required = false) Integer size
    ) {
        CrmStructuredSearchRequest query = CrmStructuredSearchRequest.ofSearch(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/orders/search", query, null)
        );
    }

    @Tool(
            name = "getMyOrders",
            description =
                    "Retrieve sales orders filtered by salesperson/creator user ID. Personal users automatically see their own attributed orders (cannot view other users' orders); company SYSTEM_ADMIN/SUPER_ADMIN may specify another employee's targetUserId.")
    public ToolResult<JsonNode> getMyOrders(
            @ToolParam(description = "Optional status filter (DRAFT, POSTED, APPROVED, COMPLETED, REFUNDED, VOID)", required = false)
            String status,
            @ToolParam(description = "Optional keyword search", required = false)
            String searchTerm,
            @ToolParam(description = "Optional employee userId. Omit for your own orders; SYSTEM_ADMIN/SUPER_ADMIN may query another employee in the same company.", required = false)
            Long targetUserId,
            @ToolParam(description = "Zero-based page index, default 0", required = false) Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10", required = false) Integer size
    ) {
        Long effectiveUserId = targetUserId;
        if (effectiveUserId == null && TenantContextHolder.isPresent()) {
            TenantContext tenant = TenantContextHolder.get();
            effectiveUserId = tenant.userId();
        }
        List<CrmStructuredSearchRequest.FilterCriterion> criteria = new ArrayList<>();
        if (effectiveUserId != null) {
            criteria.add(new CrmStructuredSearchRequest.FilterCriterion(
                    "salespersonId", "EQUAL", effectiveUserId));
        }
        if (status != null && !status.isBlank()) {
            criteria.add(new CrmStructuredSearchRequest.FilterCriterion(
                    "status", "EQUAL", status.strip().toUpperCase(Locale.ROOT)));
        }
        CrmStructuredSearchRequest searchRequest =
                CrmStructuredSearchRequest.withEqualsFilters(searchTerm, criteria, page, size);
        ScopedOrderSearchInput scopedInput = new ScopedOrderSearchInput(effectiveUserId, searchRequest);
        return executionService.execute(
                MY_ORDERS_DESC, scopedInput, null,
                () -> crmClient.post("/v1/orders/search", searchRequest, null)
        );
    }

    @Tool(name = "getOrderById", description = "Get sales order details by positive numeric order ID.")
    public ToolResult<JsonNode> getOrderById(@ToolParam(description = "Positive numeric order ID") long orderId) {
        OrderIdRequest req = new OrderIdRequest(orderId);
        return executionService.execute(
                GET_BY_ID_DESC, req, null,
                () -> crmClient.get("/v1/orders/" + req.orderId())
        );
    }

    @Tool(name = "getOrderByNumber", description = "Get sales order details by order number string.")
    public ToolResult<JsonNode> getOrderByNumber(@ToolParam(description = "Order number e.g. ORD-2026-0001") String orderNumber) {
        OrderNumberRequest req = new OrderNumberRequest(orderNumber == null ? "" : orderNumber.strip());
        return executionService.execute(
                GET_BY_NUMBER_DESC, req, null,
                () -> crmClient.get("/v1/orders/number/" + req.orderNumber())
        );
    }

    @Tool(name = "createDraftOrder", description = "Create a DRAFT order in Bronx CRM. Requires a unique idempotencyKey.")
    public ToolResult<JsonNode> createDraftOrder(
            @ToolParam(description = "Validated draft order request") CreateOrderInput input,
            @ToolParam(description = "Unique idempotency key preventing duplicate orders on retry") String idempotencyKey
    ) {
        if (input == null) {
            return new ToolResult.Error<>("VALIDATION_ERROR", "Order input payload must not be null", null);
        }
        return executionService.execute(
                CREATE_DESC, input, idempotencyKey,
                () -> crmClient.post("/v1/orders", input, idempotencyKey)
        );
    }

    @Tool(name = "updateOrderStatus", description = "Update order status (DRAFT, POSTED, APPROVED, COMPLETED, REFUNDED, VOID). Requires idempotencyKey.")
    public ToolResult<JsonNode> updateOrderStatus(
            @ToolParam(description = "Validated order status update request") UpdateOrderStatusInput input,
            @ToolParam(description = "Unique idempotency key for safe execution") String idempotencyKey
    ) {
        if (input == null) {
            return new ToolResult.Error<>("VALIDATION_ERROR", "Order status input must not be null", null);
        }
        String normalizedStatus = input.status() != null
                ? input.status().strip().toUpperCase(Locale.ROOT)
                : "";
        UpdateOrderStatusInput normalizedInput = new UpdateOrderStatusInput(
                input.orderId(),
                normalizedStatus,
                input.paymentStatus() != null ? input.paymentStatus().strip().toUpperCase(Locale.ROOT) : null,
                input.cancellationReason(),
                input.reason());
        UpdateOrderStatusBody body = new UpdateOrderStatusBody(
                normalizedInput.status(),
                normalizedInput.paymentStatus(),
                normalizedInput.cancellationReason(),
                normalizedInput.reason());
        return executionService.execute(
                UPDATE_STATUS_DESC, normalizedInput, idempotencyKey,
                () -> crmClient.patch("/v1/orders/" + normalizedInput.orderId() + "/status", body, idempotencyKey)
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(
                SEARCH_DESC, MY_ORDERS_DESC, GET_BY_ID_DESC, GET_BY_NUMBER_DESC, CREATE_DESC, UPDATE_STATUS_DESC);
    }
}
