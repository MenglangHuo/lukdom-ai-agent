package com.bronx.ai.observability.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.bronx.ai.observability.entity.AiUsageRecord;
import com.bronx.ai.observability.repository.AiUsageRecordRepository;

class UsageTrackingServiceTest {

    @Test
    void computesZeroCostForOllamaAndEstimatesModelAwareCostsForPaidProviders() {
        assertThat(UsageTrackingService.estimateCostUsd("ollama", 1000, 500))
                .isEqualByComparingTo("0.000000");

        BigDecimal openaiCost = UsageTrackingService.estimateCostUsd("openai", "gpt-4.1-mini", 1000, 500);
        BigDecimal geminiCost = UsageTrackingService.estimateCostUsd("gemini", "gemini-3.5-flash-lite", 1000, 500);
        BigDecimal claudeCost = UsageTrackingService.estimateCostUsd("anthropic", "claude-sonnet-4-5-20250929", 1000, 500);
        BigDecimal embedCost = UsageTrackingService.estimateCostUsd("gemini", "gemini-embedding-001", 1000, 0);

        assertThat(openaiCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(geminiCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(claudeCost).isGreaterThan(openaiCost);
        assertThat(embedCost).isEqualByComparingTo("0.000100");
    }

    @Test
    void clampsNegativeTokenCountsAndPersistsUsageRow() {
        AiUsageRecordRepository repo = mock(AiUsageRecordRepository.class);
        TransactionTemplate txTemplate = new TransactionTemplate(mock(PlatformTransactionManager.class));
        UsageTrackingService service = new UsageTrackingService(repo, txTemplate);

        UUID runId = UUID.randomUUID();
        int total = service.recordUsage(101L, 1001L, runId, "openai", "gpt-4o-mini", "CHAT_TURN", -5, 120, null, 250);

        assertThat(total).isEqualTo(120);
        ArgumentCaptor<AiUsageRecord> captor = ArgumentCaptor.forClass(AiUsageRecord.class);
        verify(repo).save(captor.capture());
        AiUsageRecord saved = captor.getValue();
        assertThat(saved.getCompanyId()).isEqualTo(101L);
        assertThat(saved.getPromptTokens()).isZero();
        assertThat(saved.getCompletionTokens()).isEqualTo(120);
        assertThat(saved.getTotalTokens()).isEqualTo(120);
    }
}
