package com.bronx.ai.rag.service;

import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.rag.dto.DocumentResponse;
import com.bronx.ai.rag.dto.IngestDocumentRequest;
import com.bronx.ai.rag.dto.RagSearchRequest;
import com.bronx.ai.rag.dto.RagSearchResponse;
import com.bronx.ai.context.service.ContextBuilder;
import com.bronx.ai.context.dto.ContextPolicy;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.security.context.TenantContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.UUID;
import com.bronx.ai.rag.controller.DocumentController;

/**
 * Application orchestration service backing {@link DocumentController}.
 * Coordinates file text extraction, ingestion/update/deletion, vector search,
 * bounded context assembly, and DTO mapping so the controller stays purely a thin router.
 */
@Service
public class DocumentApplicationService {

    private final DocumentIngestionService ingestionService;
    private final DocumentTextExtractor textExtractor;
    private final DocumentRetrievalService retrievalService;
    private final ContextBuilder contextBuilder;
    private final RagProperties ragProperties;

    public DocumentApplicationService(
            DocumentIngestionService ingestionService,
            DocumentTextExtractor textExtractor,
            DocumentRetrievalService retrievalService,
            ContextBuilder contextBuilder,
            RagProperties ragProperties
    ) {
        this.ingestionService = ingestionService;
        this.textExtractor = textExtractor;
        this.retrievalService = retrievalService;
        this.contextBuilder = contextBuilder;
        this.ragProperties = ragProperties;
    }

    public DocumentResponse ingest(IngestDocumentRequest request) {
        DocumentIngestionService.IngestResult result = ingestionService.ingest(
                toCommand(request)
        );
        return DocumentResponse.from(result);
    }

    public DocumentResponse upload(
            MultipartFile file,
            String title,
            String sourceRef,
            String metadataJson
    ) {
        return upload(file, title, sourceRef, metadataJson, false);
    }

    public DocumentResponse upload(
            MultipartFile file,
            String title,
            String sourceRef,
            String metadataJson,
            boolean global
    ) {
        DocumentIngestionService.IngestCommand command =
                buildCommandFromFile(file, title, sourceRef, metadataJson, global);
        return DocumentResponse.from(ingestionService.ingest(command));
    }

    public DocumentResponse update(UUID id, IngestDocumentRequest request) {
        return DocumentResponse.from(ingestionService.updateDocument(id, toCommand(request)));
    }

    public DocumentResponse replaceWithFile(
            UUID id,
            MultipartFile file,
            String title,
            String sourceRef,
            String metadataJson
    ) {
        DocumentIngestionService.IngestCommand command =
                buildCommandFromFile(file, title, sourceRef, metadataJson, false);
        return DocumentResponse.from(ingestionService.updateDocument(id, command));
    }

    public Page<DocumentResponse> listActive(Pageable pageable) {
        return ingestionService.listActiveDocuments(pageable).map(DocumentResponse::from);
    }

    public DocumentResponse get(UUID id) {
        return ingestionService.getDocument(id)
                .map(DocumentResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Document not found: " + id));
    }

    public void delete(UUID id) {
        boolean deleted = ingestionService.deleteDocument(id);
        if (!deleted) {
            throw new ResourceNotFoundException("Document not found: " + id);
        }
    }

    public RagSearchResponse search(RagSearchRequest request) {
        DocumentRetrievalService.RetrievalResult retrieval = retrievalService.retrieve(
                request.query(),
                request.topK(),
                request.minSimilarity()
        );

        ContextPolicy basePolicy = ContextPolicy.fromProperties(ragProperties);
        ContextPolicy effectivePolicy = new ContextPolicy(
                basePolicy.maxTotalTokens(),
                basePolicy.maxSystemTokens(),
                basePolicy.maxRagTokens(),
                basePolicy.maxMemoryTokens(),
                basePolicy.maxUserQueryTokens(),
                request.minSimilarity() != null ? request.minSimilarity() : basePolicy.minChunkSimilarity(),
                request.topK() != null ? request.topK() : basePolicy.maxChunks(),
                true
        );

        long companyId = TenantContextHolder.get().companyId();
        ContextBuilder.BuiltContext built = contextBuilder.buildRagContext(
                companyId,
                retrieval.query(),
                retrieval.chunks(),
                request.memoryNotes(),
                effectivePolicy
        );

        return new RagSearchResponse(
                retrieval.query(),
                companyId,
                retrieval.latencyMs(),
                retrieval.chunks().stream().map(RagSearchResponse.RetrievedChunkDto::from).toList(),
                built.citations(),
                built.totalEstimatedTokens(),
                built.ragTokensUsed(),
                built.droppedChunkCount(),
                built.injectionWarnings(),
                built.userPrompt()
        );
    }

    private static DocumentIngestionService.IngestCommand toCommand(IngestDocumentRequest request) {
        return new DocumentIngestionService.IngestCommand(
                request.title(),
                request.sourceType(),
                request.sourceRef(),
                request.content(),
                request.metadata(),
                request.isGlobalScope()
        );
    }

    private DocumentIngestionService.IngestCommand buildCommandFromFile(
            MultipartFile file,
            String title,
            String sourceRef,
            String metadataJson,
            boolean global
    ) {
        Map<String, Object> metadata = ingestionService.parseOptionalMetadataJson(metadataJson);
        DocumentTextExtractor.ExtractedFile extracted = textExtractor.extract(file, title);
        String resolvedRef = (sourceRef != null && !sourceRef.isBlank())
                ? sourceRef.strip()
                : extracted.originalFilename();
        return new DocumentIngestionService.IngestCommand(
                extracted.resolvedTitle(),
                extracted.sourceType(),
                resolvedRef,
                extracted.extractedText(),
                metadata,
                global
        );
    }
}
