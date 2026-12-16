package com.bronx.ai.agent.service.verification.impl;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.agent.service.verification.CrmVerificationSupport;
import com.bronx.ai.agent.service.verification.WriteToolVerifier;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Verifies {@code createInvoiceFromOrder} and {@code voidInvoice} via {@code GET /v1/invoices/{id}}
 * to prove invoice persistence/voiding and tenant isolation in Bronx CRM.
 */
@Component
public class InvoiceWriteVerifier implements WriteToolVerifier {

    private static final String CREATE_FROM_ORDER = "createInvoiceFromOrder";
    private static final String VOID_INVOICE = "voidInvoice";

    private final BronxCrmClient crmClient;
    private final CrmVerificationSupport support;

    public InvoiceWriteVerifier(BronxCrmClient crmClient, CrmVerificationSupport support) {
        this.crmClient = Objects.requireNonNull(crmClient, "crmClient");
        this.support = Objects.requireNonNull(support, "support");
    }

    @Override
    public boolean supports(String toolName) {
        return CREATE_FROM_ORDER.equals(toolName) || VOID_INVOICE.equals(toolName);
    }

    @Override
    public VerificationOutcome verify(long companyId, AiToolExecution execution) {
        JsonNode request = support.unwrapRequest(execution.getRequestPayload());
        JsonNode response = support.unwrapResponse(execution.getResponsePayload());

        long invoiceId = support.resolvePositiveId(request, response, "id", "invoiceId");
        if (invoiceId <= 0) {
            return VerificationOutcome.failed(
                    null,
                    "Cannot verify " + execution.getToolName() + ": missing positive invoiceId in payload");
        }
        String resourceId = Long.toString(invoiceId);

        JsonNode fetched;
        try {
            fetched = crmClient.get("/v1/invoices/" + invoiceId);
        } catch (RuntimeException ex) {
            return VerificationOutcome.failed(
                    resourceId, "Read-after-write GET /v1/invoices/" + invoiceId + " failed: " + ex.getMessage());
        }

        VerificationOutcome baseError = support.validateBaseRecord(companyId, fetched, resourceId, "invoice");
        if (baseError != null) {
            return baseError;
        }

        String actualStatus = support.text(fetched, "status");
        if (VOID_INVOICE.equals(execution.getToolName())) {
            if (!"VOID".equalsIgnoreCase(actualStatus)) {
                return VerificationOutcome.failed(
                        resourceId,
                        "Invoice " + invoiceId + " void verification failed: expected VOID but CRM has " + actualStatus);
            }
            return VerificationOutcome.verified(
                    resourceId,
                    "Verified invoice " + invoiceId + " is VOID in CRM",
                    support.toEvidenceJson(buildEvidence(invoiceId, fetched, actualStatus)));
        }

        if (actualStatus == null
                || "VOID".equalsIgnoreCase(actualStatus)
                || "CANCELLED".equalsIgnoreCase(actualStatus)
                || "DELETED".equalsIgnoreCase(actualStatus)) {
            return VerificationOutcome.failed(
                    resourceId,
                    "Created invoice " + invoiceId + " has invalid post-create status: " + actualStatus);
        }

        long requestedOrderId = support.positiveLong(request, "orderId");
        long fetchedOrderId = support.resolveNestedPositiveId(fetched, "order", "orderId");
        if (requestedOrderId > 0 && fetchedOrderId > 0 && requestedOrderId != fetchedOrderId) {
            return VerificationOutcome.failed(
                    resourceId,
                    "Invoice "
                            + invoiceId
                            + " order mismatch: requested order "
                            + requestedOrderId
                            + " but CRM linked order "
                            + fetchedOrderId);
        }

        return VerificationOutcome.verified(
                resourceId,
                "Verified invoice " + invoiceId + " exists in CRM with status " + actualStatus,
                support.toEvidenceJson(buildEvidence(invoiceId, fetched, actualStatus)));
    }

    private Map<String, Object> buildEvidence(long invoiceId, JsonNode fetched, String actualStatus) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("verifiedVia", "GET /v1/invoices/" + invoiceId);
        evidence.put("invoiceId", invoiceId);
        evidence.put("invoiceNumber", support.text(fetched, "invoiceNumber"));
        evidence.put("status", actualStatus);
        long orderId = support.resolveNestedPositiveId(fetched, "order", "orderId");
        if (orderId > 0) {
            evidence.put("orderId", orderId);
        }
        return evidence;
    }
}
