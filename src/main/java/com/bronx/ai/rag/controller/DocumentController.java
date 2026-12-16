package com.bronx.ai.rag.controller;

import com.bronx.ai.rag.dto.DocumentResponse;
import com.bronx.ai.rag.dto.IngestDocumentRequest;
import com.bronx.ai.rag.dto.RagSearchRequest;
import com.bronx.ai.rag.dto.RagSearchResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;
import com.bronx.ai.rag.service.DocumentApplicationService;

/**
 * Thin REST router for tenant-scoped RAG document endpoints.
 * Validates inputs and delegates all orchestration to {@link DocumentApplicationService}.
 */
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {

    private final DocumentApplicationService documentService;

    public DocumentController(DocumentApplicationService documentService) {
        this.documentService = documentService;
    }

    @PostMapping
    public ResponseEntity<DocumentResponse> ingestDocument(@Valid @RequestBody IngestDocumentRequest request) {
        DocumentResponse response = documentService.ingest(request);
        HttpStatus status = response.deduplicated() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentResponse> uploadDocument(
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "sourceRef", required = false) String sourceRef,
            @RequestParam(value = "metadata", required = false) String metadataJson,
            @RequestParam(value = "global", defaultValue = "false") boolean global
    ) {
        DocumentResponse response = documentService.upload(file, title, sourceRef, metadataJson, global);
        HttpStatus status = response.deduplicated() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }

    @PutMapping("/{id}")
    public DocumentResponse updateDocument(
            @PathVariable UUID id,
            @Valid @RequestBody IngestDocumentRequest request
    ) {
        return documentService.update(id, request);
    }

    @PutMapping(value = "/{id}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DocumentResponse replaceDocumentWithFile(
            @PathVariable UUID id,
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "sourceRef", required = false) String sourceRef,
            @RequestParam(value = "metadata", required = false) String metadataJson
    ) {
        return documentService.replaceWithFile(id, file, title, sourceRef, metadataJson);
    }

    @GetMapping
    public Page<DocumentResponse> listDocuments(@PageableDefault(size = 20) Pageable pageable) {
        return documentService.listActive(pageable);
    }

    @GetMapping("/{id}")
    public DocumentResponse getDocument(@PathVariable UUID id) {
        return documentService.get(id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteDocument(@PathVariable UUID id) {
        documentService.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/search")
    public RagSearchResponse searchDocuments(@Valid @RequestBody RagSearchRequest request) {
        return documentService.search(request);
    }
}
