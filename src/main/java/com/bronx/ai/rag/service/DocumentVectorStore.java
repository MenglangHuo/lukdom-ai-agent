package com.bronx.ai.rag.service;

import com.bronx.ai.rag.dto.RetrievedChunk;
import com.bronx.ai.rag.entity.AiDocument;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Native SQL / pgvector persistence & similarity-search store for {@code ai_document_chunks}.
 *
 * <p>Every retrieval explicitly restricts results to the authenticated {@code company_id}
 * plus shared platform-global baseline documents ({@code company_id IS NULL}) where
 * {@code d.status = 'ACTIVE'}, enforcing strict tenant isolation directly in SQL.</p>
 */
@Repository
public class DocumentVectorStore {

    private final JdbcClient jdbcClient;

    public DocumentVectorStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * Persists pgvector embeddings onto already-inserted chunk rows scoped to {@code companyId}
     * (or global scope when {@code companyId == null}).
     */
    public void updateChunkEmbeddings(Long companyId, Map<UUID, String> chunkVectorLiterals) {
        if (chunkVectorLiterals == null || chunkVectorLiterals.isEmpty()) {
            return;
        }
        String sql = (companyId == null)
                ? """
                  UPDATE ai_document_chunks
                     SET embedding = CAST(:embedding AS vector)
                   WHERE id = :chunkId
                     AND company_id IS NULL
                  """
                : """
                  UPDATE ai_document_chunks
                     SET embedding = CAST(:embedding AS vector)
                   WHERE id = :chunkId
                     AND company_id = :companyId
                  """;

        for (Map.Entry<UUID, String> entry : chunkVectorLiterals.entrySet()) {
            JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                    .param("embedding", entry.getValue())
                    .param("chunkId", entry.getKey());
            if (companyId != null) {
                spec = spec.param("companyId", companyId);
            }
            int updated = spec.update();
            if (updated != 1) {
                throw new IllegalStateException(
                        "Failed to bind embedding to chunk " + entry.getKey()
                                + " for company " + (companyId == null ? "GLOBAL" : companyId));
            }
        }
    }

    /**
     * Searches active document chunks belonging to {@code companyId} or shared globally
     * ({@code company_id IS NULL}), ordered by pgvector cosine similarity descending.
     */
    public List<RetrievedChunk> searchSimilar(
            long companyId,
            String queryVectorLiteral,
            int topK,
            double minSimilarity
    ) {
        String sql = """
                SELECT c.id AS chunk_id,
                       d.id AS document_id,
                       d.title AS document_title,
                       d.source_type AS source_type,
                       d.source_ref AS source_ref,
                       c.chunk_index AS chunk_index,
                       c.content AS content,
                       c.token_count AS token_count,
                       (1.0 - (c.embedding <=> CAST(:queryVector AS vector))) AS similarity_score,
                       c.metadata::text AS metadata,
                       (d.company_id IS NULL) AS is_global
                  FROM ai_document_chunks c
                  JOIN ai_documents d
                    ON d.id = c.document_id
                   AND d.company_id IS NOT DISTINCT FROM c.company_id
                 WHERE (c.company_id = :companyId OR c.company_id IS NULL)
                   AND d.status = 'ACTIVE'
                   AND c.embedding IS NOT NULL
                   AND (1.0 - (c.embedding <=> CAST(:queryVector AS vector))) >= :minSimilarity
                 ORDER BY c.embedding <=> CAST(:queryVector AS vector) ASC
                 LIMIT :topK
                """;

        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("queryVector", queryVectorLiteral)
                .param("minSimilarity", minSimilarity)
                .param("topK", topK)
                .query((rs, rowNum) -> new RetrievedChunk(
                        rs.getObject("chunk_id", UUID.class),
                        rs.getObject("document_id", UUID.class),
                        rs.getString("document_title"),
                        AiDocument.DocumentSourceType.valueOf(rs.getString("source_type")),
                        rs.getString("source_ref"),
                        rs.getInt("chunk_index"),
                        rs.getString("content"),
                        rs.getObject("token_count", Integer.class),
                        rs.getDouble("similarity_score"),
                        rs.getString("metadata"),
                        rs.getBoolean("is_global")
                ))
                .list();
    }
}
