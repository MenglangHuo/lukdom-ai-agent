package com.bronx.ai.rag.repository;

import com.bronx.ai.rag.domain.AiDocument;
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
 * <p>All query methods that accept {@code companyId} enforce tenant isolation at the
 * query level — never rely solely on application-layer filtering.</p>
 */
@Repository
public interface AiDocumentRepository extends JpaRepository<AiDocument, UUID> {

    /**
     * Fetch a document by its primary key <em>and</em> tenant guard.
     * Returns {@link Optional#empty()} when the id exists but belongs to a different tenant.
     */
    Optional<AiDocument> findByIdAndCompanyId(UUID id, long companyId);

    /**
     * Duplicate-detection: find an existing document by its content fingerprint within a tenant.
     */
    Optional<AiDocument> findByCompanyIdAndContentHash(long companyId, String contentHash);

    /**
     * Paginated listing of documents filtered by tenant and processing status.
     */
    Page<AiDocument> findByCompanyIdAndStatus(
            long companyId,
            AiDocument.DocumentStatus status,
            Pageable pageable);

    /**
     * Atomic status transition that also stamps {@code updated_at}.
     * Must be called inside an active transaction (caller is responsible).
     *
     * @return number of rows affected (0 if the document does not belong to the tenant)
     */
    @Modifying
    @Query("""
            UPDATE AiDocument d
               SET d.status    = :status,
                   d.updatedAt = :now
             WHERE d.id        = :id
               AND d.companyId = :companyId
            """)
    int updateStatus(
            @Param("id") UUID id,
            @Param("companyId") long companyId,
            @Param("status") AiDocument.DocumentStatus status,
            @Param("now") Instant now);
}
