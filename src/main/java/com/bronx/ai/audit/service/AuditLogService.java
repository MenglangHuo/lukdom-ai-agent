package com.bronx.ai.audit.service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.audit.entity.AiAuditLog;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.audit.repository.AiAuditLogRepository;

/**
 * Append-only security & compliance audit service for {@code ai_audit_logs}.
 * Writes in an independent {@code REQUIRES_NEW} transaction and scrubs sensitive keys so
 * raw tokens, secrets, passwords, or excessive payloads are never stored.
 */
@Service
public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);
    private static final int MAX_DETAIL_STRING_LENGTH = 500;
    private static final Set<String> SENSITIVE_KEY_FRAGMENTS =
            Set.of("token", "jwt", "secret", "password", "authorization", "apikey", "api_key");

    private final AiAuditLogRepository auditLogRepository;
    private final TransactionTemplate requiresNewTx;
    private final JsonMapper jsonMapper;

    public AuditLogService(
            AiAuditLogRepository auditLogRepository,
            PlatformTransactionManager transactionManager,
            JsonMapper jsonMapper) {
        this.auditLogRepository = Objects.requireNonNull(auditLogRepository, "auditLogRepository");
        TransactionTemplate template =
                new TransactionTemplate(Objects.requireNonNull(transactionManager, "transactionManager"));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx = template;
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public void recordEvent(
            long companyId,
            Long actorUserId,
            UUID runId,
            String eventType,
            String resourceType,
            String resourceId,
            AuditOutcome outcome,
            String ipAddress,
            Map<String, Object> details) {
        if (companyId <= 0 || eventType == null || eventType.isBlank() || outcome == null) {
            return;
        }
        String sanitizedDetailsJson = sanitizeDetailsToJson(details);
        String truncatedResourceId = truncate(resourceId, 128);
        String truncatedResourceType = truncate(resourceType, 80);
        String truncatedEventType = truncate(eventType, 100);
        String truncatedIp = truncate(ipAddress, 64);

        String traceId = truncate(com.bronx.ai.observability.context.CorrelationContextHolder.currentTraceIdOrNull(), 64);
        try {
            requiresNewTx.executeWithoutResult(
                    status -> {
                        AiAuditLog entity = new AiAuditLog(
                                companyId,
                                actorUserId,
                                runId,
                                truncatedEventType,
                                truncatedResourceType,
                                truncatedResourceId,
                                outcome,
                                truncatedIp,
                                sanitizedDetailsJson);
                        entity.setTraceId(traceId);
                        auditLogRepository.save(entity);
                    });
        } catch (RuntimeException ex) {
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("eventType", truncatedEventType)
                    .addKeyValue("outcome", outcome)
                    .setCause(ex)
                    .log("Failed to persist audit log event");
        }
    }

    @Transactional(readOnly = true)
    public Page<AiAuditLog> listForCompany(long companyId, String eventType, Pageable pageable) {
        if (eventType != null && !eventType.isBlank()) {
            return auditLogRepository.findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
                    companyId, eventType.strip(), pageable);
        }
        return auditLogRepository.findByCompanyIdOrderByCreatedAtDesc(companyId, pageable);
    }

    String sanitizeDetailsToJson(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return "{}";
        }
        Map<String, Object> scrubbed = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : details.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            if (isSensitiveKey(entry.getKey())) {
                scrubbed.put(entry.getKey(), "[REDACTED]");
                continue;
            }
            Object val = entry.getValue();
            if (val instanceof String s) {
                scrubbed.put(entry.getKey(), truncate(s, MAX_DETAIL_STRING_LENGTH));
            } else {
                scrubbed.put(entry.getKey(), val);
            }
        }
        try {
            return jsonMapper.writeValueAsString(scrubbed);
        } catch (RuntimeException ex) {
            return "{\"serializationError\":true}";
        }
    }

    private static boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String fragment : SENSITIVE_KEY_FRAGMENTS) {
            if (lower.contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
