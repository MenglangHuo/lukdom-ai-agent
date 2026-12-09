package com.bronx.ai.tools.order;

import com.bronx.ai.tools.CrmToolModule;
import com.bronx.ai.tools.ToolDescriptor;
import com.bronx.ai.tools.ToolResult;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.audit.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import com.bronx.ai.tools.client.CrmSearchQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;

/**
 * Spring AI tools for searching, inspecting, and creating draft orders in Bronx CRM ({@code /v1/orders}).
 */
@Component
public class OrderTools implements CrmToolModule {

    private static final String DOMAIN = "order";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchOrders", DOMAIN, "Search company sales orders",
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

    @Tool(name = "searchOrders", description = "Search sales orders in the company by keyword or customer.")
    public ToolResult<JsonNode> searchOrders(
            @ToolParam(description = "Search term") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0") Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10") Integer size
    ) {
        CrmSearchQuery query = CrmSearchQuery.of(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/orders/search", query, null)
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

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, GET_BY_ID_DESC, GET_BY_NUMBER_DESC, CREATE_DESC);
    }
}
