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
 * Spring AI tools for reading products and catalog pricing from Bronx CRM ({@code /v1/products}).
 */
@Component
public class ProductTools implements CrmToolModule {

    private static final String DOMAIN = "product";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchProducts", DOMAIN, "Search products in the company catalog by name, SKU, or keyword",
            ToolRiskLevel.READ_ONLY, Set.of("PRODUCT:READ"), false
    );
    private static final ToolDescriptor GET_DESC = new ToolDescriptor(
            "getProductById", DOMAIN, "Retrieve detailed product and variant info by numeric product ID",
            ToolRiskLevel.READ_ONLY, Set.of("PRODUCT:READ"), false
    );

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public ProductTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record ProductIdRequest(@Positive long productId) {}

    @Tool(name = "searchProducts", description = "Search products in the company catalog by keyword or SKU.")
    public ToolResult<JsonNode> searchProducts(
            @ToolParam(description = "Search term such as SKU or product name") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0") Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10") Integer size
    ) {
        CrmSearchQuery query = CrmSearchQuery.of(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/products/search", query, null)
        );
    }

    @Tool(name = "getProductById", description = "Fetch product details and variants by positive numeric product ID.")
    public ToolResult<JsonNode> getProductById(
            @ToolParam(description = "Positive numeric product ID") long productId
    ) {
        ProductIdRequest req = new ProductIdRequest(productId);
        return executionService.execute(
                GET_DESC, req, null,
                () -> crmClient.get("/v1/products/" + req.productId())
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, GET_DESC);
    }
}
