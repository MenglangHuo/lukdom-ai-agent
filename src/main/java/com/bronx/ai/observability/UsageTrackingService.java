package com.bronx.ai.observability;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Persists LLM token usage and estimated cost rows to {@code ai_usage_records} in short
 * standalone transactions outside slow LLM HTTP calls.
 */
@Service
public class UsageTrackingService {

    private static final Logger log = LoggerFactory.getLogger(UsageTrackingService.class);

    private final AiUsageRecordRepository usageRepository;
    private final TransactionTemplate transactionTemplate;

    public UsageTrackingService(
            AiUsageRecordRepository usageRepository, TransactionTemplate transactionTemplate) {
        this.usageRepository = Objects.requireNonNull(usageRepository, "usageRepository");
        this.transactionTemplate =
                Objects.requireNonNull(transactionTemplate, "transactionTemplate");
    }

    public int recordUsage(
            long companyId,
            Long userId,
            UUID runId,
            String provider,
            String modelName,
            String operationType,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            Integer latencyMs) {
        int safePrompt = promptTokens != null ? Math.max(0, promptTokens) : 0;
        int safeCompletion = completionTokens != null ? Math.max(0, completionTokens) : 0;
        int safeTotal =
                totalTokens != null
                        ? Math.max(totalTokens, safePrompt + safeCompletion)
                        : safePrompt + safeCompletion;

        String safeProvider =
                (provider == null || provider.isBlank()) ? "unknown" : truncate(provider, 50);
        String safeModel =
                (modelName == null || modelName.isBlank()) ? "unknown" : truncate(modelName, 150);
        String safeOperation =
                (operationType == null || operationType.isBlank())
                        ? "CHAT_TURN"
                        : truncate(operationType, 40);
        BigDecimal estimatedCost = estimateCostUsd(safeProvider, safePrompt, safeCompletion);

        String traceId = CorrelationContextHolder.currentTraceIdOrNull();
        String safeTraceId = traceId != null ? truncate(traceId, 64) : null;
        try {
            transactionTemplate.executeWithoutResult(
                    status -> {
                        AiUsageRecord record = new AiUsageRecord(
                                companyId,
                                userId,
                                runId,
                                safeProvider,
                                safeModel,
                                safeOperation,
                                safePrompt,
                                safeCompletion,
                                safeTotal,
                                estimatedCost,
                                latencyMs);
                        record.setTraceId(safeTraceId);
                        usageRepository.save(record);
                    });
        } catch (RuntimeException ex) {
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("runId", runId)
                    .setCause(ex)
                    .log("Failed to persist AI usage telemetry");
        }
        return safeTotal;
    }

    @Transactional(readOnly = true)
    public Page<AiUsageRecord> listForCompany(long companyId, Pageable pageable) {
        return usageRepository.findByCompanyIdOrderByCreatedAtDesc(companyId, pageable);
    }

    static BigDecimal estimateCostUsd(String provider, int promptTokens, int completionTokens) {
        if ("ollama".equalsIgnoreCase(provider)) {
            return BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
        }
        // Conservative nominal fallback rate when paid providers are routed
        BigDecimal inputCost =
                BigDecimal.valueOf(promptTokens)
                        .multiply(new BigDecimal("0.0000015"));
        BigDecimal outputCost =
                BigDecimal.valueOf(completionTokens)
                        .multiply(new BigDecimal("0.0000060"));
        return inputCost.add(outputCost).setScale(6, RoundingMode.HALF_UP);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
