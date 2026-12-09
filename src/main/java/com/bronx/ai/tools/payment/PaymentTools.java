package com.bronx.ai.tools.payment;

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
 * Spring AI tools for reading payment records and invoice payment histories in Bronx CRM ({@code /v1/payments}).
 */
@Component
public class PaymentTools implements CrmToolModule {

    private static final String DOMAIN = "payment";

    private static final ToolDescriptor SEARCH_DESC = new ToolDescriptor(
            "searchPayments", DOMAIN, "Search company payment records",
            ToolRiskLevel.READ_ONLY, Set.of("PAYMENT:READ"), false
    );
    private static final ToolDescriptor GET_BY_ID_DESC = new ToolDescriptor(
            "getPaymentById", DOMAIN, "Retrieve payment details by numeric payment ID",
            ToolRiskLevel.READ_ONLY, Set.of("PAYMENT:READ"), false
    );
    private static final ToolDescriptor BY_INVOICE_DESC = new ToolDescriptor(
            "getPaymentsByInvoice", DOMAIN, "List all payments applied to an invoice ID or invoice number",
            ToolRiskLevel.READ_ONLY, Set.of("PAYMENT:READ"), false
    );

    private final BronxCrmClient crmClient;
    private final ToolExecutionService executionService;

    public PaymentTools(BronxCrmClient crmClient, ToolExecutionService executionService) {
        this.crmClient = crmClient;
        this.executionService = executionService;
    }

    public record PaymentIdRequest(@Positive long paymentId) {}

    public record InvoiceIdentifierRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "invalid invoiceIdentifier format")
            String invoiceIdentifier
    ) {}

    @Tool(name = "searchPayments", description = "Search payments in the company.")
    public ToolResult<JsonNode> searchPayments(
            @ToolParam(description = "Search term") String searchTerm,
            @ToolParam(description = "Zero-based page index, default 0") Integer page,
            @ToolParam(description = "Page size between 1 and 50, default 10") Integer size
    ) {
        CrmSearchQuery query = CrmSearchQuery.of(searchTerm, page, size);
        return executionService.execute(
                SEARCH_DESC, query, null,
                () -> crmClient.post("/v1/payments/search", query, null)
        );
    }

    @Tool(name = "getPaymentById", description = "Get payment details by positive numeric payment ID.")
    public ToolResult<JsonNode> getPaymentById(@ToolParam(description = "Positive numeric payment ID") long paymentId) {
        PaymentIdRequest req = new PaymentIdRequest(paymentId);
        return executionService.execute(
                GET_BY_ID_DESC, req, null,
                () -> crmClient.get("/v1/payments/" + req.paymentId())
        );
    }

    @Tool(name = "getPaymentsByInvoice", description = "Get all payments associated with an invoice ID or invoice number.")
    public ToolResult<JsonNode> getPaymentsByInvoice(
            @ToolParam(description = "Invoice ID or invoice number") String invoiceIdentifier
    ) {
        InvoiceIdentifierRequest req = new InvoiceIdentifierRequest(
                invoiceIdentifier == null ? "" : invoiceIdentifier.strip());
        return executionService.execute(
                BY_INVOICE_DESC, req, null,
                () -> crmClient.get("/v1/payments/" + req.invoiceIdentifier() + "/invoice")
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, GET_BY_ID_DESC, BY_INVOICE_DESC);
    }
}
