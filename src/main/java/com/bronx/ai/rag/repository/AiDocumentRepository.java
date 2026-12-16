package com.bronx.ai.rag.repository;

import com.bronx.ai.rag.entity.AiDocument;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link AiDocument}.
 *
 * <p>Supports tenant-isolated documents ({@code company_id = :companyId}) and shared
 * platform-global baseline documents ({@code company_id IS NULL}).</p>
 */
@Repository
public interface AiDocumentRepository extends JpaRepository<AiDocument, UUID> {

    Optional<AiDocument> findByIdAndCompanyId(UUID id, Long companyId);

    Optional<AiDocument> findByIdAndCompanyIdIsNull(UUID id);

    @Query("""
            SELECT d
              FROM AiDocument d
             WHERE d.id = :id
               AND (d.companyId = :companyId OR d.companyId IS NULL)
            """)
    Optional<AiDocument> findByIdAccessibleToCompany(
            @Param("id") UUID id,
            @Param("companyId") long companyId);

    Optional<AiDocument> findByCompanyIdAndContentHash(Long companyId, String contentHash);

    Optional<AiDocument> findByCompanyIdIsNullAndContentHash(String contentHash);

    @Query("""
            SELECT d
              FROM AiDocument d
             WHERE d.status = :status
               AND (d.companyId = :companyId OR d.companyId IS NULL)
             ORDER BY CASE WHEN d.companyId IS NULL THEN 1 ELSE 0 END ASC, d.updatedAt DESC
            """)
    Page<AiDocument> findGlobalOrCompanyByStatus(
            @Param("companyId") long companyId,
            @Param("status") AiDocument.DocumentStatus status,
            Pageable pageable);

    @Modifying
    @Query("""
            UPDATE AiDocument d
               SET d.status    = :status,
                   d.updatedAt = :now
             WHERE d.id        = :id
               AND ((:companyId IS NULL AND d.companyId IS NULL) OR d.companyId = :companyId)
            """)
    int updateStatus(
            @Param("id") UUID id,
            @Param("companyId") Long companyId,
            @Param("status") AiDocument.DocumentStatus status,
            @Param("now") Instant now);
}
