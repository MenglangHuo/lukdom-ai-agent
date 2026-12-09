package com.bronx.ai.rag.repository;

import com.bronx.ai.rag.domain.AiDocumentChunk;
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
 * {@link com.bronx.ai.rag.retrieval.DocumentVectorStore}.
 */
@Repository
public interface AiDocumentChunkRepository extends JpaRepository<AiDocumentChunk, UUID> {

    List<AiDocumentChunk> findByDocumentIdAndCompanyIdOrderByChunkIndexAsc(UUID documentId, long companyId);

    @Modifying
    @Query("""
            DELETE FROM AiDocumentChunk c
             WHERE c.document.id = :documentId
               AND c.companyId   = :companyId
            """)
    void deleteByDocumentIdAndCompanyId(
            @Param("documentId") UUID documentId,
            @Param("companyId") long companyId);

    long countByDocumentIdAndCompanyId(UUID documentId, long companyId);
}
