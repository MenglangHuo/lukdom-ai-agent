package com.bronx.ai.tools.service.crm;

import com.bronx.ai.tools.annotation.CrmToolModule;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.service.ToolExecutionService;
import com.bronx.ai.tools.client.BronxCrmClient;
import com.bronx.ai.tools.dto.CrmSearchQuery;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Spring AI tools for searching, reading, issuing from orders, and voiding invoices in Bronx CRM
 * ({@code /v1/invoices}).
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
    private static final ToolDescriptor CREATE_FROM_ORDER_DESC = new ToolDescriptor(
            "createInvoiceFromOrder", DOMAIN,
            "Issue an invoice from an approved sales order (FINANCIAL_MUTATION; requires approval)",
            ToolRiskLevel.FINANCIAL_MUTATION, Set.of("INVOICE:CREATE"), true
    );
    private static final ToolDescriptor VOID_DESC = new ToolDescriptor(
            "voidInvoice", DOMAIN,
            "Void an unpaid invoice and roll back stock (FINANCIAL_MUTATION; requires approval)",
            ToolRiskLevel.FINANCIAL_MUTATION, Set.of("INVOICE:UPDATE"), true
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

    public record CreateInvoiceFromOrderInput(
            @Positive Long orderId,
            @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "invalid orderNumber format")
            String orderNumber,
            @DecimalMin("0.00") BigDecimal discount,
            @Pattern(regexp = "^(FLAT|PERCENTAGE)$", message = "discountType must be FLAT or PERCENTAGE")
            String discountType,
            @DecimalMin("0.00") BigDecimal paymentAmount,
            @Size(max = 5000) String notes
    ) {
        @AssertTrue(message = "Either orderId or orderNumber is required")
        public boolean hasOrderReference() {
            return orderId != null || (orderNumber != null && !orderNumber.isBlank());
        }
    }

    public record VoidInvoiceInput(
            @Positive long invoiceId,
            @NotBlank @Size(max = 1000) String reason
    ) {}

    private record VoidInvoiceBody(String reason) {}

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

    @Tool(name = "createInvoiceFromOrder", description = "Issue a CRM invoice from an approved sales order. Requires human approval and unique idempotencyKey.")
    public ToolResult<JsonNode> createInvoiceFromOrder(
            @ToolParam(description = "Validated create-invoice-from-order payload") CreateInvoiceFromOrderInput input,
            @ToolParam(description = "Unique idempotency key") String idempotencyKey
    ) {
        if (input == null) {
            return new ToolResult.Error<>("VALIDATION_ERROR", "Invoice input payload must not be null", null);
        }
        return executionService.execute(
                CREATE_FROM_ORDER_DESC, input, idempotencyKey,
                () -> crmClient.post("/v1/invoices/from-order", input, idempotencyKey)
        );
    }

    @Tool(name = "voidInvoice", description = "Void an unpaid CRM invoice with reason. Requires human approval and unique idempotencyKey.")
    public ToolResult<JsonNode> voidInvoice(
            @ToolParam(description = "Validated void-invoice payload") VoidInvoiceInput input,
            @ToolParam(description = "Unique idempotency key") String idempotencyKey
    ) {
        if (input == null) {
            return new ToolResult.Error<>("VALIDATION_ERROR", "Void invoice input must not be null", null);
        }
        VoidInvoiceBody body = new VoidInvoiceBody(input.reason() != null ? input.reason().strip() : "");
        return executionService.execute(
                VOID_DESC, input, idempotencyKey,
                () -> crmClient.post("/v1/invoices/" + input.invoiceId() + "/void", body, idempotencyKey)
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(
                SEARCH_DESC,
                GET_BY_ID_DESC,
                GET_BY_NUMBER_DESC,
                CREATE_FROM_ORDER_DESC,
                VOID_DESC);
    }
}
