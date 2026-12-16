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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Spring AI tools for reading and recording customer payments in Bronx CRM ({@code /v1/payments}).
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
    private static final ToolDescriptor CREATE_PAYMENT_DESC = new ToolDescriptor(
            "createPayment", DOMAIN,
            "Record a payment against an invoice (FINANCIAL_MUTATION; requires approval)",
            ToolRiskLevel.FINANCIAL_MUTATION, Set.of("PAYMENT:CREATE"), true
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

    public record CreatePaymentInput(
            @Positive Long invoiceId,
            @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "invalid invoiceNumber format")
            String invoiceNumber,
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @DecimalMin("0.00") BigDecimal discountAmount,
            @NotBlank
            @Pattern(
                    regexp = "^(CASH|BANK_TRANSFER|CREDIT_CARD|DEBIT_CARD|CHECK|MOBILE_PAYMENT|E_WALLET|OTHER)$",
                    message = "invalid paymentMethod")
            String paymentMethod,
            String paymentDate,
            @Size(max = 100) String referenceNumber,
            @Size(max = 50) String bankAccount,
            @Size(max = 5000) String notes
    ) {
        @AssertTrue(message = "Either invoiceId or invoiceNumber is required")
        public boolean hasInvoiceReference() {
            return invoiceId != null || (invoiceNumber != null && !invoiceNumber.isBlank());
        }
    }

    private record CreatePaymentBody(
            Long invoiceId,
            String invoiceNumber,
            BigDecimal amount,
            BigDecimal discountAmount,
            String paymentDate,
            String paymentMethod,
            String referenceNumber,
            String bankAccount,
            String notes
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

    @Tool(name = "createPayment", description = "Record a payment against an invoice. Requires human approval and unique idempotencyKey.")
    public ToolResult<JsonNode> createPayment(
            @ToolParam(description = "Validated payment input") CreatePaymentInput input,
            @ToolParam(description = "Unique idempotency key preventing duplicate payments") String idempotencyKey
    ) {
        if (input == null) {
            return new ToolResult.Error<>("VALIDATION_ERROR", "Payment input payload must not be null", null);
        }
        String normalizedMethod = input.paymentMethod() != null
                ? input.paymentMethod().strip().toUpperCase(Locale.ROOT)
                : "";
        String normalizedDate = (input.paymentDate() == null || input.paymentDate().isBlank())
                ? LocalDateTime.now(ZoneOffset.UTC).toString()
                : input.paymentDate().strip();
        CreatePaymentInput normalizedInput = new CreatePaymentInput(
                input.invoiceId(),
                input.invoiceNumber(),
                input.amount(),
                input.discountAmount() != null ? input.discountAmount() : BigDecimal.ZERO,
                normalizedMethod,
                normalizedDate,
                input.referenceNumber(),
                input.bankAccount(),
                input.notes());
        CreatePaymentBody body = new CreatePaymentBody(
                normalizedInput.invoiceId(),
                normalizedInput.invoiceNumber(),
                normalizedInput.amount(),
                normalizedInput.discountAmount(),
                normalizedInput.paymentDate(),
                normalizedInput.paymentMethod(),
                normalizedInput.referenceNumber(),
                normalizedInput.bankAccount(),
                normalizedInput.notes());
        return executionService.execute(
                CREATE_PAYMENT_DESC, normalizedInput, idempotencyKey,
                () -> crmClient.post("/v1/payments", body, idempotencyKey)
        );
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(SEARCH_DESC, GET_BY_ID_DESC, BY_INVOICE_DESC, CREATE_PAYMENT_DESC);
    }
}
