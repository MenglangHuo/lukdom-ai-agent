-- Allow platform-global RAG documents & chunks (company_id IS NULL) visible across all companies,
-- while tenant-specific documents (company_id = <tenant>) remain strictly isolated to that company.

ALTER TABLE ai_documents
    ALTER COLUMN company_id DROP NOT NULL;

ALTER TABLE ai_document_chunks
    ALTER COLUMN company_id DROP NOT NULL;

ALTER TABLE ai_documents
    ADD CONSTRAINT chk_ai_documents_company_id_positive
        CHECK (company_id IS NULL OR company_id > 0);

ALTER TABLE ai_document_chunks
    ADD CONSTRAINT chk_ai_document_chunks_company_id_positive
        CHECK (company_id IS NULL OR company_id > 0);

-- Standard UNIQUE (company_id, content_hash) treats NULLs as distinct in PostgreSQL,
-- so enforce uniqueness across global documents explicitly.
CREATE UNIQUE INDEX uq_ai_documents_global_hash
    ON ai_documents (content_hash)
    WHERE company_id IS NULL;

CREATE INDEX idx_ai_documents_global_status_updated
    ON ai_documents (status, updated_at DESC)
    WHERE company_id IS NULL;

CREATE INDEX idx_ai_document_chunks_global_doc
    ON ai_document_chunks (document_id, chunk_index ASC)
    WHERE company_id IS NULL;
