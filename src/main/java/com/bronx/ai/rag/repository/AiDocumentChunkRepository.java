package com.bronx.ai.rag.repository;

import com.bronx.ai.rag.entity.AiDocumentChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link AiDocumentChunk}.
 * Vector embedding storage and cosine-distance retrieval live in
 * {@link com.bronx.ai.rag.service.DocumentVectorStore}.
 */
@Repository
public interface AiDocumentChunkRepository extends JpaRepository<AiDocumentChunk, UUID> {

    List<AiDocumentChunk> findByDocumentIdAndCompanyIdOrderByChunkIndexAsc(UUID documentId, long companyId);

    @Modifying
    @Query("""
            DELETE FROM AiDocumentChunk c
             WHERE c.document.id = :documentId
               AND ((:companyId IS NULL AND c.companyId IS NULL) OR c.companyId = :companyId)
            """)
    void deleteByDocumentIdAndScope(
            @Param("documentId") UUID documentId,
            @Param("companyId") Long companyId);

    @Query("""
            SELECT COUNT(c)
              FROM AiDocumentChunk c
             WHERE c.document.id = :documentId
               AND ((:companyId IS NULL AND c.companyId IS NULL) OR c.companyId = :companyId)
            """)
    long countByDocumentIdAndScope(
            @Param("documentId") UUID documentId,
            @Param("companyId") Long companyId);
}
