package com.bronx.ai.audit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.audit.repository.AiAuditLogRepository;

class AuditLogServiceTest {

    @Test
    void scrubsSensitiveKeysAndTruncatesLongValuesInDetailsJson() {
        AuditLogService service =
                new AuditLogService(
                        mock(AiAuditLogRepository.class),
                        mock(PlatformTransactionManager.class),
                        JsonMapper.builder().build());

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("authorizationHeader", "Bearer eyJ.secret.jwt");
        details.put("apiKey", "sk-live-123");
        details.put("passwordHash", "bcrypt...");
        details.put("toolName", "createDraftOrder");
        details.put("notes", "x".repeat(600));

        String json = service.sanitizeDetailsToJson(details);

        assertThat(json).contains("\"[REDACTED]\"");
        assertThat(json).doesNotContain("eyJ.secret.jwt");
        assertThat(json).doesNotContain("sk-live-123");
        assertThat(json).doesNotContain("bcrypt...");
        assertThat(json).contains("\"toolName\":\"createDraftOrder\"");
        assertThat(json.length()).isLessThan(700);
    }
}
