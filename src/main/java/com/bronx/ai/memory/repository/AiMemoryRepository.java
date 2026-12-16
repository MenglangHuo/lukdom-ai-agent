package com.bronx.ai.memory.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.bronx.ai.memory.entity.AiMemory;
import com.bronx.ai.memory.enums.MemoryScope;

@Repository
public interface AiMemoryRepository extends JpaRepository<AiMemory, UUID> {

    Optional<AiMemory> findByIdAndCompanyId(UUID id, long companyId);

    Optional<AiMemory> findByCompanyIdAndScopeAndUserIdAndMemoryKeyAndActiveTrue(
            long companyId,
            MemoryScope scope,
            Long userId,
            String memoryKey
    );

    Optional<AiMemory> findByCompanyIdAndScopeAndUserIdIsNullAndMemoryKeyAndActiveTrue(
            long companyId,
            MemoryScope scope,
            String memoryKey
    );

    @Query("""
            SELECT m
              FROM AiMemory m
             WHERE m.companyId = :companyId
               AND m.active = TRUE
               AND (m.expiresAt IS NULL OR m.expiresAt > :now)
               AND (
                    (m.scope = 'USER_PREFERENCE' AND m.userId = :userId)
                    OR (m.scope = 'COMPANY' AND m.userId IS NULL)
               )
             ORDER BY m.updatedAt DESC
            """)
    List<AiMemory> findActiveVisiblePreferences(
            @Param("companyId") long companyId,
            @Param("userId") long userId,
            @Param("now") Instant now,
            Pageable pageable
    );

    @Query("""
            SELECT m
              FROM AiMemory m
             WHERE m.companyId = :companyId
               AND m.scope = 'CONVERSATION_SUMMARY'
               AND m.memoryKey = :memoryKey
               AND m.userId = :userId
               AND m.active = TRUE
               AND (m.expiresAt IS NULL OR m.expiresAt > :now)
            """)
    Optional<AiMemory> findActiveConversationSummary(
            @Param("companyId") long companyId,
            @Param("userId") long userId,
            @Param("memoryKey") String memoryKey,
            @Param("now") Instant now
    );
}
