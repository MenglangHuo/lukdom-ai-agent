package com.bronx.ai.agent.service.verification.impl;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.agent.service.verification.CrmVerificationSupport;
import com.bronx.ai.agent.service.verification.WriteToolVerifier;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Verifies {@code createPayment} writes via {@code GET /v1/payments/{id}} to confirm payment
 * persistence, invoice association, amount consistency, and non-failed status.
 */
@Component
public class PaymentWriteVerifier implements WriteToolVerifier {

    private static final String TOOL_NAME = "createPayment";

    private final BronxCrmClient crmClient;
    private final CrmVerificationSupport support;

    public PaymentWriteVerifier(BronxCrmClient crmClient, CrmVerificationSupport support) {
        this.crmClient = Objects.requireNonNull(crmClient, "crmClient");
        this.support = Objects.requireNonNull(support, "support");
    }

    @Override
    public boolean supports(String toolName) {
        return TOOL_NAME.equals(toolName);
    }

    @Override
    public VerificationOutcome verify(long companyId, AiToolExecution execution) {
        JsonNode request = support.unwrapRequest(execution.getRequestPayload());
        JsonNode response = support.unwrapResponse(execution.getResponsePayload());

        long paymentId = support.resolvePositiveId(request, response, "id", "paymentId");
        if (paymentId <= 0) {
            return VerificationOutcome.failed(
                    null, "Cannot verify createPayment: missing positive paymentId in payload");
        }
        String resourceId = Long.toString(paymentId);

        JsonNode fetched;
        try {
            fetched = crmClient.get("/v1/payments/" + paymentId);
        } catch (RuntimeException ex) {
            return VerificationOutcome.failed(
                    resourceId, "Read-after-write GET /v1/payments/" + paymentId + " failed: " + ex.getMessage());
        }

        VerificationOutcome baseError = support.validateBaseRecord(companyId, fetched, resourceId, "payment");
        if (baseError != null) {
            return baseError;
        }

        String actualStatus = support.text(fetched, "status");
        if (actualStatus == null
                || "FAILED".equalsIgnoreCase(actualStatus)
                || "CANCELLED".equalsIgnoreCase(actualStatus)) {
            return VerificationOutcome.failed(
                    resourceId, "Payment " + paymentId + " has non-active status after creation: " + actualStatus);
        }

        long requestedInvoiceId = support.positiveLong(request, "invoiceId");
        long fetchedInvoiceId = support.resolveNestedPositiveId(fetched, "invoice", "invoiceId");
        if (requestedInvoiceId > 0 && fetchedInvoiceId > 0 && requestedInvoiceId != fetchedInvoiceId) {
            return VerificationOutcome.failed(
                    resourceId,
                    "Payment "
                            + paymentId
                            + " invoice mismatch: requested invoice "
                            + requestedInvoiceId
                            + " but CRM linked invoice "
                            + fetchedInvoiceId);
        }

        BigDecimal requestedAmount = support.decimal(request, "amount");
        BigDecimal fetchedAmount = support.decimal(fetched, "amount");
        if (requestedAmount != null
                && fetchedAmount != null
                && requestedAmount.compareTo(fetchedAmount) != 0) {
            return VerificationOutcome.failed(
                    resourceId,
                    "Payment "
                            + paymentId
                            + " amount mismatch: requested "
                            + requestedAmount
                            + " but CRM recorded "
                            + fetchedAmount);
        }

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("verifiedVia", "GET /v1/payments/" + paymentId);
        evidence.put("paymentId", paymentId);
        evidence.put("paymentNumber", support.text(fetched, "paymentNumber"));
        evidence.put("status", actualStatus);
        if (fetchedInvoiceId > 0) {
            evidence.put("invoiceId", fetchedInvoiceId);
        }
        if (fetchedAmount != null) {
            evidence.put("amount", fetchedAmount);
        }
        return VerificationOutcome.verified(
                resourceId,
                "Verified payment " + paymentId + " (" + actualStatus + ") in CRM",
                support.toEvidenceJson(evidence));
    }
}
