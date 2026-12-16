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
 * Spring AI tools for reading company customers from Bronx CRM ({@code /v1/customers}).
 */
@Component
public class CustomerTools implements CrmToolModule {

    private static final String DOMAIN = "customer";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchCustomers", DOMAIN, "Search company customers by name, code, or keyword",
            ToolRiskLevel.READ_ONLY, Set.of("CUSTOMER:READ"), false
    );
    private static final ToolDescriptor GET_DESC = new ToolDescriptor(
            "getCustomerById", DOMAIN, "Retrieve a single customer's details by numeric CRM ID",
            ToolRiskLevel.READ_ONLY, Set.of("CUSTOMER:READ"), false
    );

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public CustomerTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record CustomerIdRequest(@Positive long customerId) {}

    @Tool(name = "searchCustomers", description = "Search customers in the user's company by keyword, name, or code.")
    public ToolResult<JsonNode> searchCustomers(
            @ToolParam(description = "Free-text search term") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0") Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10") Integer size
    ) {
        CrmSearchQuery query = CrmSearchQuery.of(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/customers/search", query, null)
        );
    }

    @Tool(name = "getCustomerById", description = "Fetch a customer record by positive numeric CRM customer ID.")
    public ToolResult<JsonNode> getCustomerById(
            @ToolParam(description = "Positive numeric customer ID") long customerId
    ) {
        CustomerIdRequest req = new CustomerIdRequest(customerId);
        return executionService.execute(
                GET_DESC, req, null,
                () -> crmClient.get("/v1/customers/" + req.customerId())
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, GET_DESC);
    }
}
