package com.bronx.ai.rag.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity representing a single text chunk of a {@link AiDocument} in {@code ai_document_chunks}.
 *
 * <p>Note: The pgvector {@code embedding vector(768)} column is managed and queried via native SQL
 * in {@code DocumentVectorStore} so Hibernate {@code ddl-auto=validate} remains clean without
 * custom vector type mappings and regular chunk queries never fetch large vector payloads.</p>
 */
@Entity
@Table(
        name = "ai_document_chunks",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_ai_document_chunks_doc_idx",
                columnNames = {"document_id", "chunk_index"}
        )
)
public class AiDocumentChunk {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "company_id", updatable = false)
    private Long companyId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "document_id", nullable = false, updatable = false)
    private AiDocument document;

    @Column(name = "chunk_index", nullable = false)
    private int chunkIndex;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "token_count")
    private Integer tokenCount;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", columnDefinition = "jsonb", nullable = false)
    private String metadata;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AiDocumentChunk() {}

    public AiDocumentChunk(
            Long companyId,
            AiDocument document,
            int chunkIndex,
            String content,
            Integer tokenCount,
            String metadata) {
        this.companyId = companyId;
        this.document = document;
        this.chunkIndex = chunkIndex;
        this.content = content;
        this.tokenCount = tokenCount;
        this.metadata = (metadata != null) ? metadata : "{}";
    }

    @PrePersist
    void onPrePersist() {
        this.createdAt = Instant.now();
        if (this.metadata == null) {
            this.metadata = "{}";
        }
    }

    public UUID getId() {
        return id;
    }

    public Long getCompanyId() {
        return companyId;
    }

    public boolean isGlobal() {
        return companyId == null;
    }

    public AiDocument getDocument() {
        return document;
    }

    public int getChunkIndex() {
        return chunkIndex;
    }

    public String getContent() {
        return content;
    }

    public Integer getTokenCount() {
        return tokenCount;
    }

    public String getMetadata() {
        return metadata;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AiDocumentChunk other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return (id != null) ? id.hashCode() : System.identityHashCode(this);
    }
}
