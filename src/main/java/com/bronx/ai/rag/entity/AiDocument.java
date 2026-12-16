package com.bronx.ai.rag.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity representing a RAG source document stored in the {@code ai_documents} table.
 * <p>
 * Each document belongs to exactly one tenant (identified by {@code companyId}) and is
 * uniquely identified within that tenant by its SHA-256 {@code contentHash}.
 * </p>
 */
@Entity
@Table(
        name = "ai_documents",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_ai_documents_company_hash",
                columnNames = {"company_id", "content_hash"}
        )
)
public class AiDocument {

    // -------------------------------------------------------------------------
    // Inner enums
    // -------------------------------------------------------------------------

    public enum DocumentSourceType {
        PDF, DOCX, TEXT, URL, CRM_EXPORT, MANUAL
    }

    public enum DocumentStatus {
        PENDING, ACTIVE, FAILED, DELETED
    }

    // -------------------------------------------------------------------------
    // Fields
    // -------------------------------------------------------------------------

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "company_id", updatable = false)
    private Long companyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 50)
    private DocumentSourceType sourceType;

    @Column(name = "source_ref", length = 500)
    private String sourceRef;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private DocumentStatus status;

    /**
     * Arbitrary document-level metadata serialised as a JSON string.
     * Stored in a PostgreSQL {@code jsonb} column.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", columnDefinition = "jsonb", nullable = false)
    private String metadata;

    @Column(name = "uploaded_by")
    private Long uploadedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // -------------------------------------------------------------------------
    // Constructors
    // -------------------------------------------------------------------------

    /** No-arg constructor required by JPA. */
    protected AiDocument() {}

    /**
     * Full constructor used by application code.
     *
     * @param companyId   tenant identifier — resolved from {@code TenantContext}, never from client input
     * @param sourceType  origin of the document
     * @param sourceRef   optional external reference (URL, file path, …)
     * @param title       human-readable document title
     * @param contentHash SHA-256 hex digest of the raw document content
     * @param status      initial processing status
     * @param metadata    JSON-serialised metadata map (use {@code "{}"} when empty)
     * @param uploadedBy  optional user-id of the uploader
     */
    public AiDocument(
            Long companyId,
            DocumentSourceType sourceType,
            String sourceRef,
            String title,
            String contentHash,
            DocumentStatus status,
            String metadata,
            Long uploadedBy) {
        this.companyId = companyId;
        this.sourceType = sourceType;
        this.sourceRef = sourceRef;
        this.title = title;
        this.contentHash = contentHash;
        this.status = status;
        this.metadata = (metadata != null) ? metadata : "{}";
        this.uploadedBy = uploadedBy;
    }

    // -------------------------------------------------------------------------
    // JPA lifecycle callbacks
    // -------------------------------------------------------------------------

    @PrePersist
    void onPrePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) {
            this.status = DocumentStatus.PENDING;
        }
        if (this.metadata == null) {
            this.metadata = "{}";
        }
    }

    @PreUpdate
    void onPreUpdate() {
        this.updatedAt = Instant.now();
    }

    // -------------------------------------------------------------------------
    // Accessors (read-only via getters; mutation via dedicated setters)
    // -------------------------------------------------------------------------

    public UUID getId() {
        return id;
    }

    public Long getCompanyId() {
        return companyId;
    }

    public boolean isGlobal() {
        return companyId == null;
    }

    public DocumentSourceType getSourceType() {
        return sourceType;
    }

    public void setSourceType(DocumentSourceType sourceType) {
        this.sourceType = sourceType;
    }

    public String getSourceRef() {
        return sourceRef;
    }

    public void setSourceRef(String sourceRef) {
        this.sourceRef = sourceRef;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public DocumentStatus getStatus() {
        return status;
    }

    public void setStatus(DocumentStatus status) {
        this.status = status;
    }

    public String getMetadata() {
        return metadata;
    }

    public void setMetadata(String metadata) {
        this.metadata = (metadata != null) ? metadata : "{}";
    }

    public Long getUploadedBy() {
        return uploadedBy;
    }

    public void setUploadedBy(Long uploadedBy) {
        this.uploadedBy = uploadedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    // -------------------------------------------------------------------------
    // Object overrides
    // -------------------------------------------------------------------------

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AiDocument other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return (id != null) ? id.hashCode() : System.identityHashCode(this);
    }

    @Override
    public String toString() {
        return "AiDocument{id=" + id + ", companyId=" + companyId
                + ", title='" + title + "', status=" + status + '}';
    }
}
