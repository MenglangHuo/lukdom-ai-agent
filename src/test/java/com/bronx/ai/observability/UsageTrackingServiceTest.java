package com.bronx.ai.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class UsageTrackingServiceTest {

    @Test
    void computesZeroCostForOllamaAndEstimatesPositiveCostForPaidProviders() {
        assertThat(UsageTrackingService.estimateCostUsd("ollama", 1000, 500))
                .isEqualByComparingTo("0.000000");

        BigDecimal openaiCost = UsageTrackingService.estimateCostUsd("openai", 1000, 500);
        assertThat(openaiCost).isGreaterThan(BigDecimal.ZERO);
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
