package com.bronx.ai.rag.ingestion;

import com.bronx.ai.api.GlobalExceptionHandler.DuplicateDocumentException;
import com.bronx.ai.api.GlobalExceptionHandler.ResourceNotFoundException;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.rag.domain.AiDocument;
import com.bronx.ai.rag.domain.AiDocumentChunk;
import com.bronx.ai.rag.embedding.EmbeddingService;
import com.bronx.ai.rag.repository.AiDocumentChunkRepository;
import com.bronx.ai.rag.repository.AiDocumentRepository;
import com.bronx.ai.rag.retrieval.DocumentVectorStore;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates tenant-scoped document ingestion, updates, listing, and deletion.
 *
 * <p>Enforces company-admin / document-management RBAC for mutations, splits database
 * transactions around slow {@link EmbeddingService} HTTP calls, and keeps existing
 * active policy chunks live while replacement embeddings are generated.</p>
 */
@Service
public class DocumentIngestionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestionService.class);

    private final AiDocumentRepository documentRepository;
    private final AiDocumentChunkRepository chunkRepository;
    private final DocumentVectorStore vectorStore;
    private final ChunkingService chunkingService;
    private final EmbeddingService embeddingService;
    private final RagProperties ragProperties;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;

    public DocumentIngestionService(
            AiDocumentRepository documentRepository,
            AiDocumentChunkRepository chunkRepository,
            DocumentVectorStore vectorStore,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            RagProperties ragProperties,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper
    ) {
        this.documentRepository = documentRepository;
        this.chunkRepository = chunkRepository;
        this.vectorStore = vectorStore;
        this.chunkingService = chunkingService;
        this.embeddingService = embeddingService;
        this.ragProperties = ragProperties;
        this.transactionTemplate = transactionTemplate;
        this.jsonMapper = jsonMapper;
    }

    public record IngestCommand(
            String title,
            AiDocument.DocumentSourceType sourceType,
            String sourceRef,
            String content,
            Map<String, Object> metadata
    ) {}

    public record IngestResult(
            UUID documentId,
            String title,
            AiDocument.DocumentSourceType sourceType,
            String sourceRef,
            AiDocument.DocumentStatus status,
            int chunkCount,
            boolean deduplicated,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public IngestResult ingest(IngestCommand command) {
        TenantContext caller = TenantContextHolder.get();
        requireManagePermission(caller, "DOCUMENT:WRITE");

        long companyId = caller.companyId();
        long userId = caller.userId();

        String normalizedContent = command.content().strip();
        String contentHash = sha256Hex(normalizedContent);
        String metadataJson = serializeMetadata(command.metadata());

        // Short TX 1: Idempotency check & PENDING registration
        PendingRegistration registration = transactionTemplate.execute(status -> {
            Optional<AiDocument> existingOpt =
                    documentRepository.findByCompanyIdAndContentHash(companyId, contentHash);
            if (existingOpt.isPresent()) {
                AiDocument existing = existingOpt.get();
                if (existing.getStatus() == AiDocument.DocumentStatus.ACTIVE) {
                    long count = chunkRepository.countByDocumentIdAndCompanyId(existing.getId(), companyId);
                    return new PendingRegistration(existing.getId(), existing.getTitle(),
                            existing.getSourceType(), existing.getSourceRef(), existing.getCreatedAt(),
                            existing.getUpdatedAt(), (int) count, true);
                }
                chunkRepository.deleteByDocumentIdAndCompanyId(existing.getId(), companyId);
                existing.setTitle(command.title().strip());
                existing.setSourceType(command.sourceType());
                existing.setSourceRef(command.sourceRef());
                existing.setMetadata(metadataJson);
                existing.setUploadedBy(userId);
                existing.setStatus(AiDocument.DocumentStatus.PENDING);
                AiDocument saved = documentRepository.save(existing);
                return new PendingRegistration(saved.getId(), saved.getTitle(),
                        saved.getSourceType(), saved.getSourceRef(), saved.getCreatedAt(),
                        saved.getUpdatedAt(), 0, false);
            }

            AiDocument doc = new AiDocument(
                    companyId,
                    command.sourceType(),
                    command.sourceRef(),
                    command.title().strip(),
                    contentHash,
                    AiDocument.DocumentStatus.PENDING,
                    metadataJson,
                    userId
            );
            AiDocument saved = documentRepository.save(doc);
            return new PendingRegistration(saved.getId(), saved.getTitle(),
                    saved.getSourceType(), saved.getSourceRef(), saved.getCreatedAt(),
                    saved.getUpdatedAt(), 0, false);
        });

        if (registration == null) {
            throw new IllegalStateException("Document registration returned null");
        }
        if (registration.alreadyActive()) {
            log.atInfo()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("documentId", registration.documentId())
                    .log("Document ingestion skipped (content hash already ACTIVE)");
            return new IngestResult(
                    registration.documentId(),
                    registration.title(),
                    registration.sourceType(),
                    registration.sourceRef(),
                    AiDocument.DocumentStatus.ACTIVE,
                    registration.existingChunkCount(),
                    true,
                    registration.createdAt(),
                    registration.updatedAt()
            );
        }

        // Step 2 (OUTSIDE DB transaction): chunk + generate embeddings
        List<String> chunkTexts = chunkingService.chunk(
                normalizedContent,
                ragProperties.chunkSizeChars(),
                ragProperties.chunkOverlapChars()
        );
        if (chunkTexts.isEmpty()) {
            markFailed(registration.documentId(), companyId);
            throw new IllegalArgumentException("Document content produced zero indexable chunks");
        }

        List<String> vectorLiterals;
        try {
            vectorLiterals = embeddingService.embedBatchAsVectorLiterals(chunkTexts);
        } catch (RuntimeException ex) {
            markFailed(registration.documentId(), companyId);
            throw ex;
        }

        // Short TX 2: persist chunks, bind pgvector columns, mark document ACTIVE
        Instant completedAt = transactionTemplate.execute(status -> {
            AiDocument managedDoc = documentRepository.findByIdAndCompanyId(registration.documentId(), companyId)
                    .orElseThrow(() -> new IllegalStateException("Registered document disappeared: " + registration.documentId()));

            persistChunksAndVectors(companyId, managedDoc, chunkTexts, vectorLiterals);

            Instant now = Instant.now();
            documentRepository.updateStatus(managedDoc.getId(), companyId, AiDocument.DocumentStatus.ACTIVE, now);
            return now;
        });

        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("documentId", registration.documentId())
                .addKeyValue("chunkCount", chunkTexts.size())
                .log("Ingested and indexed RAG document");

        return new IngestResult(
                registration.documentId(),
                registration.title(),
                registration.sourceType(),
                registration.sourceRef(),
                AiDocument.DocumentStatus.ACTIVE,
                chunkTexts.size(),
                false,
                registration.createdAt(),
                completedAt != null ? completedAt : Instant.now()
        );
    }

    /**
     * Updates an existing company document (metadata-only if content hash is unchanged,
     * or atomic chunk/vector replacement when content changes). Existing active chunks remain
     * searchable until replacement embeddings succeed.
     */
    public IngestResult updateDocument(UUID documentId, IngestCommand command) {
        TenantContext caller = TenantContextHolder.get();
        requireManagePermission(caller, "DOCUMENT:WRITE");

        long companyId = caller.companyId();
        long userId = caller.userId();

        String normalizedContent = command.content().strip();
        String newContentHash = sha256Hex(normalizedContent);
        String metadataJson = serializeMetadata(command.metadata());

        // Short TX 1: Validate existence, tenant ownership, hash uniqueness, and handle metadata-only update
        UpdatePrep prep = transactionTemplate.execute(status -> {
            AiDocument existing = documentRepository.findByIdAndCompanyId(documentId, companyId)
                    .filter(doc -> doc.getStatus() != AiDocument.DocumentStatus.DELETED)
                    .orElseThrow(() -> new ResourceNotFoundException("Document not found: " + documentId));

            Optional<AiDocument> colliding =
                    documentRepository.findByCompanyIdAndContentHash(companyId, newContentHash);
            if (colliding.isPresent() && !colliding.get().getId().equals(documentId)) {
                throw new DuplicateDocumentException(
                        "Another document in this company already has identical content: " + colliding.get().getId());
            }

            if (newContentHash.equals(existing.getContentHash())
                    && existing.getStatus() == AiDocument.DocumentStatus.ACTIVE) {
                existing.setTitle(command.title().strip());
                existing.setSourceType(command.sourceType());
                existing.setSourceRef(command.sourceRef());
                existing.setMetadata(metadataJson);
                existing.setUploadedBy(userId);
                AiDocument saved = documentRepository.saveAndFlush(existing);
                int chunkCount = (int) chunkRepository.countByDocumentIdAndCompanyId(saved.getId(), companyId);
                return new UpdatePrep(saved.getCreatedAt(), saved.getUpdatedAt(), chunkCount, false);
            }

            return new UpdatePrep(existing.getCreatedAt(), existing.getUpdatedAt(), 0, true);
        });

        if (prep == null) {
            throw new IllegalStateException("Document update preparation returned null");
        }
        if (!prep.contentChanged()) {
            log.atInfo()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("documentId", documentId)
                    .log("Updated RAG document metadata without re-embedding");
            return new IngestResult(
                    documentId,
                    command.title().strip(),
                    command.sourceType(),
                    command.sourceRef(),
                    AiDocument.DocumentStatus.ACTIVE,
                    prep.existingChunkCount(),
                    false,
                    prep.createdAt(),
                    prep.updatedAt()
            );
        }

        // Step 2 (OUTSIDE DB transaction): chunk & embed replacement content
        // Note: existing ACTIVE chunks stay live until TX 2 swaps them atomically.
        List<String> chunkTexts = chunkingService.chunk(
                normalizedContent,
                ragProperties.chunkSizeChars(),
                ragProperties.chunkOverlapChars()
        );
        if (chunkTexts.isEmpty()) {
            throw new IllegalArgumentException("Updated document content produced zero indexable chunks");
        }
        List<String> vectorLiterals = embeddingService.embedBatchAsVectorLiterals(chunkTexts);

        // Short TX 2: atomically purge old chunks, write new chunks + vectors, and update doc fields
        Instant updatedAt = transactionTemplate.execute(status -> {
            AiDocument managedDoc = documentRepository.findByIdAndCompanyId(documentId, companyId)
                    .filter(doc -> doc.getStatus() != AiDocument.DocumentStatus.DELETED)
                    .orElseThrow(() -> new ResourceNotFoundException("Document not found: " + documentId));

            chunkRepository.deleteByDocumentIdAndCompanyId(documentId, companyId);
            chunkRepository.flush();

            persistChunksAndVectors(companyId, managedDoc, chunkTexts, vectorLiterals);

            managedDoc.setTitle(command.title().strip());
            managedDoc.setSourceType(command.sourceType());
            managedDoc.setSourceRef(command.sourceRef());
            managedDoc.setContentHash(newContentHash);
            managedDoc.setMetadata(metadataJson);
            managedDoc.setUploadedBy(userId);
            managedDoc.setStatus(AiDocument.DocumentStatus.ACTIVE);
            AiDocument saved = documentRepository.saveAndFlush(managedDoc);
            return saved.getUpdatedAt();
        });

        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("documentId", documentId)
                .addKeyValue("chunkCount", chunkTexts.size())
                .log("Updated RAG document content and re-indexed vectors");

        return new IngestResult(
                documentId,
                command.title().strip(),
                command.sourceType(),
                command.sourceRef(),
                AiDocument.DocumentStatus.ACTIVE,
                chunkTexts.size(),
                false,
                prep.createdAt(),
                updatedAt != null ? updatedAt : Instant.now()
        );
    }

    @Transactional(readOnly = true)
    public Page<IngestResult> listActiveDocuments(Pageable pageable) {
        long companyId = TenantContextHolder.get().companyId();
        return documentRepository.findByCompanyIdAndStatus(companyId, AiDocument.DocumentStatus.ACTIVE, pageable)
                .map(doc -> {
                    int count = (int) chunkRepository.countByDocumentIdAndCompanyId(doc.getId(), companyId);
                    return new IngestResult(
                            doc.getId(),
                            doc.getTitle(),
                            doc.getSourceType(),
                            doc.getSourceRef(),
                            doc.getStatus(),
                            count,
                            false,
                            doc.getCreatedAt(),
                            doc.getUpdatedAt()
                    );
                });
    }

    @Transactional(readOnly = true)
    public Optional<IngestResult> getDocument(UUID documentId) {
        long companyId = TenantContextHolder.get().companyId();
        return documentRepository.findByIdAndCompanyId(documentId, companyId)
                .filter(doc -> doc.getStatus() != AiDocument.DocumentStatus.DELETED)
                .map(doc -> {
                    int count = (int) chunkRepository.countByDocumentIdAndCompanyId(doc.getId(), companyId);
                    return new IngestResult(
                            doc.getId(),
                            doc.getTitle(),
                            doc.getSourceType(),
                            doc.getSourceRef(),
                            doc.getStatus(),
                            count,
                            false,
                            doc.getCreatedAt(),
                            doc.getUpdatedAt()
                    );
                });
    }

    @Transactional
    public boolean deleteDocument(UUID documentId) {
        TenantContext caller = TenantContextHolder.get();
        requireManagePermission(caller, "DOCUMENT:DELETE");

        long companyId = caller.companyId();
        Optional<AiDocument> docOpt = documentRepository.findByIdAndCompanyId(documentId, companyId);
        if (docOpt.isEmpty() || docOpt.get().getStatus() == AiDocument.DocumentStatus.DELETED) {
            return false;
        }
        chunkRepository.deleteByDocumentIdAndCompanyId(documentId, companyId);
        documentRepository.updateStatus(documentId, companyId, AiDocument.DocumentStatus.DELETED, Instant.now());
        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("documentId", documentId)
                .log("Soft-deleted RAG document and purged chunks");
        return true;
    }

    public Map<String, Object> parseOptionalMetadataJson(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return Map.of();
        }
        try {
            return jsonMapper.readValue(metadataJson, new TypeReference<>() {});
        } catch (Exception ex) {
            throw new IllegalArgumentException("metadata must be a valid JSON object", ex);
        }
    }

    private void persistChunksAndVectors(
            long companyId,
            AiDocument managedDoc,
            List<String> chunkTexts,
            List<String> vectorLiterals
    ) {
        List<AiDocumentChunk> chunksToSave = new ArrayList<>(chunkTexts.size());
        for (int i = 0; i < chunkTexts.size(); i++) {
            String text = chunkTexts.get(i);
            int approxTokens = Math.max(1, (int) Math.ceil(text.length() / 4.0d));
            chunksToSave.add(new AiDocumentChunk(
                    companyId,
                    managedDoc,
                    i,
                    text,
                    approxTokens,
                    "{}"
            ));
        }

        List<AiDocumentChunk> savedChunks = chunkRepository.saveAll(chunksToSave);
        chunkRepository.flush();

        Map<UUID, String> vectorMap = new LinkedHashMap<>(savedChunks.size());
        for (int i = 0; i < savedChunks.size(); i++) {
            vectorMap.put(savedChunks.get(i).getId(), vectorLiterals.get(i));
        }
        vectorStore.updateChunkEmbeddings(companyId, vectorMap);
    }

    private static void requireManagePermission(TenantContext caller, String specificPermission) {
        if (!caller.isCompanyAdminOrHasPermission(specificPermission)) {
            throw new AccessDeniedException(
                    "Only company admins or authorized document managers can modify company documents");
        }
    }

    private void markFailed(UUID documentId, long companyId) {
        transactionTemplate.executeWithoutResult(status ->
                documentRepository.updateStatus(documentId, companyId, AiDocument.DocumentStatus.FAILED, Instant.now())
        );
    }

    private String serializeMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "{}";
        }
        try {
            return jsonMapper.writeValueAsString(metadata);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid metadata payload", ex);
        }
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record PendingRegistration(
            UUID documentId,
            String title,
            AiDocument.DocumentSourceType sourceType,
            String sourceRef,
            Instant createdAt,
            Instant updatedAt,
            int existingChunkCount,
            boolean alreadyActive
    ) {}

    private record UpdatePrep(
            Instant createdAt,
            Instant updatedAt,
            int existingChunkCount,
            boolean contentChanged
    ) {}
}
