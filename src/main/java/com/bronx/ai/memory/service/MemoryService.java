package com.bronx.ai.memory.service;

import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.memory.config.MemoryProperties;
import com.bronx.ai.memory.entity.AiMemory;
import com.bronx.ai.memory.repository.AiMemoryRepository;
import com.bronx.ai.memory.enums.MemoryScope;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages tiered, TTL-filtered, tenant- and user-isolated memories across
 * {@code USER_PREFERENCE}, {@code COMPANY}, and {@code CONVERSATION_SUMMARY}.
 */
@Service
public class MemoryService {

    private final AiMemoryRepository memoryRepository;
    private final MemoryPolicyValidator policyValidator;
    private final MemoryProperties memoryProperties;

    public MemoryService(
            AiMemoryRepository memoryRepository,
            MemoryPolicyValidator policyValidator,
            MemoryProperties memoryProperties
    ) {
        this.memoryRepository = memoryRepository;
        this.policyValidator = policyValidator;
        this.memoryProperties = memoryProperties;
    }

    @Transactional
    public AiMemory upsertUserPreference(
            String memoryKey,
            String content,
            BigDecimal confidence,
            Integer ttlDays
    ) {
        TenantContext tenant = TenantContextHolder.get();
        Instant expiresAt = resolveExpiry(ttlDays, memoryProperties.defaultPreferenceTtlDays());
        return upsertInternal(
                tenant.companyId(),
                tenant.userId(),
                MemoryScope.USER_PREFERENCE,
                memoryKey,
                content,
                confidence,
                expiresAt
        );
    }

    @Transactional
    public AiMemory upsertCompanyMemory(
            String memoryKey,
            String content,
            BigDecimal confidence,
            Integer ttlDays
    ) {
        TenantContext tenant = TenantContextHolder.get();
        if (!tenant.isCompanyAdminOrHasPermission("MEMORY:WRITE")) {
            throw new AccessDeniedException("Only company administrators can write COMPANY-scope memories");
        }
        Instant expiresAt = ttlDays != null ? Instant.now().plus(ttlDays, ChronoUnit.DAYS) : null;
        return upsertInternal(
                tenant.companyId(),
                null,
                MemoryScope.COMPANY,
                memoryKey,
                content,
                confidence,
                expiresAt
        );
    }

    @Transactional
    public AiMemory upsertConversationSummary(
            long companyId,
            long userId,
            UUID conversationId,
            String summaryContent
    ) {
        String key = conversationSummaryKey(conversationId);
        Instant expiresAt = Instant.now().plus(memoryProperties.defaultPreferenceTtlDays(), ChronoUnit.DAYS);
        return upsertInternal(
                companyId,
                userId,
                MemoryScope.CONVERSATION_SUMMARY,
                key,
                summaryContent,
                BigDecimal.ONE,
                expiresAt
        );
    }

    @Transactional(readOnly = true)
    public List<AiMemory> listActiveVisibleMemoriesForCurrentUser() {
        TenantContext tenant = TenantContextHolder.get();
        return memoryRepository.findActiveVisiblePreferences(
                tenant.companyId(),
                tenant.userId(),
                Instant.now(),
                PageRequest.of(0, memoryProperties.maxActiveMemoriesPerPrompt())
        );
    }

    /**
     * Builds ordered non-authoritative memory notes for {@code ContextBuilder}:
     * optional conversation summary first, followed by active unexpired user & company preferences.
     */
    @Transactional(readOnly = true)
    public List<String> buildPromptMemoryNotes(
            long companyId,
            long userId,
            UUID conversationId
    ) {
        Instant now = Instant.now();
        List<String> notes = new ArrayList<>();

        if (conversationId != null) {
            memoryRepository.findActiveConversationSummary(
                            companyId, userId, conversationSummaryKey(conversationId), now)
                    .ifPresent(summary -> notes.add("[CONVERSATION_SUMMARY] " + summary.getContent()));
        }

        List<AiMemory> prefs = memoryRepository.findActiveVisiblePreferences(
                companyId,
                userId,
                now,
                PageRequest.of(0, memoryProperties.maxActiveMemoriesPerPrompt())
        );
        for (AiMemory mem : prefs) {
            notes.add("[" + mem.getScope() + ":" + mem.getMemoryKey() + "] " + mem.getContent());
        }
        return List.copyOf(notes);
    }

    @Transactional
    public void deactivateMemory(UUID memoryId) {
        TenantContext tenant = TenantContextHolder.get();
        AiMemory memory = memoryRepository.findByIdAndCompanyId(memoryId, tenant.companyId())
                .orElseThrow(() -> new ResourceNotFoundException("Memory not found: " + memoryId));

        if (memory.getScope() == MemoryScope.COMPANY) {
            if (!tenant.isCompanyAdminOrHasPermission("MEMORY:WRITE")) {
                throw new AccessDeniedException("Only company administrators can delete COMPANY memories");
            }
        } else if (memory.getUserId() == null || memory.getUserId() != tenant.userId()) {
            throw new ResourceNotFoundException("Memory not found: " + memoryId);
        }

        memory.deactivate();
        memoryRepository.save(memory);
    }

    private AiMemory upsertInternal(
            long companyId,
            Long userId,
            MemoryScope scope,
            String rawKey,
            String rawContent,
            BigDecimal confidence,
            Instant expiresAt
    ) {
        String key = rawKey != null ? rawKey.strip() : null;
        String content = rawContent != null ? rawContent.strip() : null;
        policyValidator.validateUpsert(scope, userId, key, content, confidence);

        Optional<AiMemory> existing = (userId != null)
                ? memoryRepository.findByCompanyIdAndScopeAndUserIdAndMemoryKeyAndActiveTrue(
                        companyId, scope, userId, key)
                : memoryRepository.findByCompanyIdAndScopeAndUserIdIsNullAndMemoryKeyAndActiveTrue(
                        companyId, scope, key);

        if (existing.isPresent()) {
            AiMemory target = existing.get();
            target.setContent(content);
            target.setConfidence(confidence != null ? confidence : BigDecimal.ONE);
            target.setExpiresAt(expiresAt);
            return memoryRepository.saveAndFlush(target);
        }

        return memoryRepository.saveAndFlush(
                new AiMemory(companyId, userId, scope, key, content, confidence, expiresAt));
    }

    private static Instant resolveExpiry(Integer ttlDays, int defaultDays) {
        int effectiveDays = (ttlDays != null && ttlDays > 0) ? ttlDays : defaultDays;
        return Instant.now().plus(effectiveDays, ChronoUnit.DAYS);
    }

    private static String conversationSummaryKey(UUID conversationId) {
        return "conv:" + conversationId;
    }
}
