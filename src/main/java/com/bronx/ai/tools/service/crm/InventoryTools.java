package com.bronx.ai.tools.service.crm;

import com.bronx.ai.tools.annotation.CrmToolModule;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.service.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import com.bronx.ai.tools.dto.CrmSearchQuery;
import jakarta.validation.constraints.Positive;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;

/**
 * Spring AI tools for checking warehouse stock and low-stock alerts in Bronx CRM ({@code /v1/stocks}).
 */
@Component
public class InventoryTools implements CrmToolModule {

    private static final String DOMAIN = "inventory";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchStock", DOMAIN, "Search inventory stock records across warehouses",
            ToolRiskLevel.READ_ONLY, Set.of("STOCK:READ"), false
    );
    private static final ToolDescriptor AVAILABLE_DESC = new ToolDescriptor(
            "getAvailableStock", DOMAIN, "Check available stock quantity for a variantId and optional warehouseId",
            ToolRiskLevel.READ_ONLY, Set.of("STOCK:READ"), false
    );
    private static final ToolDescriptor LOW_STOCK_DESC = new ToolDescriptor(
            "getLowStockProducts", DOMAIN, "List products currently below low-stock threshold",
            ToolRiskLevel.READ_ONLY, Set.of("STOCK:READ"), false
    );

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public InventoryTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record AvailableStockRequest(
            @Positive long variantId,
            @Positive Long warehouseId
    ) {}

    @Tool(name = "searchStock", description = "Search current stock levels across company warehouses.")
    public ToolResult<JsonNode> searchStock(
            @ToolParam(description = "Product or warehouse search term") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0") Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10") Integer size
    ) {
        CrmSearchQuery query = CrmSearchQuery.of(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/stocks/search", query, null)
        );
    }

    @Tool(name = "getAvailableStock", description = "Get real-time available stock quantity for a variantId and optional warehouseId.")
    public ToolResult<JsonNode> getAvailableStock(
            @ToolParam(description = "Positive numeric product variant ID") long variantId,
            @ToolParam(description = "Optional positive warehouse ID") Long warehouseId
    ) {
        AvailableStockRequest req = new AvailableStockRequest(variantId, warehouseId);
        String path = warehouseId != null
                ? "/v1/stocks/available?variantId=" + req.variantId() + "&warehouseId=" + req.warehouseId()
                : "/v1/stocks/available?variantId=" + req.variantId();
        return executionService.execute(
                AVAILABLE_DESC, req, null,
                () -> crmClient.get(path)
        );
    }

    @Tool(name = "getLowStockProducts", description = "Retrieve low-stock products for the company.")
    public ToolResult<JsonNode> getLowStockProducts() {
        return executionService.execute(
                LOW_STOCK_DESC, null, null,
                () -> crmClient.get("/v1/stocks/low-stock")
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, AVAILABLE_DESC, LOW_STOCK_DESC);
    }
}
