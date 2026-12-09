package com.bronx.ai.tools.invoice;

import com.bronx.ai.tools.CrmToolModule;
import com.bronx.ai.tools.ToolDescriptor;
import com.bronx.ai.tools.ToolResult;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.audit.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import com.bronx.ai.tools.client.CrmSearchQuery;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;

/**
 * Spring AI tools for reading and searching invoices in Bronx CRM ({@code /v1/invoices}).
 */
@Component
public class InvoiceTools implements CrmToolModule {

    private static final String DOMAIN = "invoice";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchInvoices", DOMAIN, "Search company invoices",
            ToolRiskLevel.READ_ONLY, Set.of("INVOICE:READ"), false
    );
    private static final ToolDescriptor GET_BY_ID_DESC = new ToolDescriptor(
            "getInvoiceById", DOMAIN, "Retrieve invoice details by numeric invoice ID",
            ToolRiskLevel.READ_ONLY, Set.of("INVOICE:READ"), false
    );
    private static final ToolDescriptor GET_BY_NUMBER_DESC = new ToolDescriptor(
            "getInvoiceByNumber", DOMAIN, "Retrieve invoice details by invoice number",
            ToolRiskLevel.READ_ONLY, Set.of("INVOICE:READ"), false
    );

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public InvoiceTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record InvoiceIdRequest(@Positive long invoiceId) {}

    public record InvoiceNumberRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "invalid invoiceNumber format")
            String invoiceNumber
    ) {}

    @Tool(name = "searchInvoices", description = "Search invoices in the company by keyword, number, or customer.")
    public ToolResult<JsonNode> searchInvoices(
            @ToolParam(description = "Search term") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0") Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10") Integer size
    ) {
        CrmSearchQuery query = CrmSearchQuery.of(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/invoices/search", query, null)
        );
    }

    @Tool(name = "getInvoiceById", description = "Get invoice details by positive numeric invoice ID.")
    public ToolResult<JsonNode> getInvoiceById(@ToolParam(description = "Positive numeric invoice ID") long invoiceId) {
        InvoiceIdRequest req = new InvoiceIdRequest(invoiceId);
        return executionService.execute(
                GET_BY_ID_DESC, req, null,
                () -> crmClient.get("/v1/invoices/" + req.invoiceId())
        );
    }

    @Tool(name = "getInvoiceByNumber", description = "Get invoice details by invoice number string.")
    public ToolResult<JsonNode> getInvoiceByNumber(@ToolParam(description = "Invoice number") String invoiceNumber) {
        InvoiceNumberRequest req = new InvoiceNumberRequest(invoiceNumber == null ? "" : invoiceNumber.strip());
        return executionService.execute(
                GET_BY_NUMBER_DESC, req, null,
                () -> crmClient.get("/v1/invoices/number/" + req.invoiceNumber())
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, GET_BY_ID_DESC, GET_BY_NUMBER_DESC);
    }
}
