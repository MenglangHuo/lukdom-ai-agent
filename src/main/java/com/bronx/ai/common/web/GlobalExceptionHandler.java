package com.bronx.ai.common.web;

import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.common.exception.DuplicateDocumentException;
import com.bronx.ai.common.exception.IdempotencyConflictException;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.provider.service.ModelRoutingService;
import com.bronx.ai.rag.service.EmbeddingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.net.URI;
import java.util.List;

/**
 * Centralized RFC 7807 {@link ProblemDetail} exception translator.
 * Never leaks stack traces, SQL, or internal credentials to HTTP callers.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleNotFound(ResourceNotFoundException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        detail.setTitle("Resource Not Found");
        detail.setType(URI.create("urn:bronx:ai:error:not-found"));
        return detail;
    }

    @ExceptionHandler(DuplicateDocumentException.class)
    public ProblemDetail handleDuplicateDocument(DuplicateDocumentException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Duplicate Document");
        detail.setType(URI.create("urn:bronx:ai:error:duplicate-document"));
        return detail;
    }

    @ExceptionHandler(InvalidStateTransitionException.class)
    public ProblemDetail handleInvalidStateTransition(InvalidStateTransitionException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Invalid Agent State Transition");
        detail.setType(URI.create("urn:bronx:ai:error:invalid-state-transition"));
        return detail;
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ProblemDetail handleIdempotencyConflict(IdempotencyConflictException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Idempotency Conflict");
        detail.setType(URI.create("urn:bronx:ai:error:idempotency-conflict"));
        return detail;
    }

    @ExceptionHandler(ConcurrentCoordinationException.class)
    public ProblemDetail handleConcurrentCoordination(ConcurrentCoordinationException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Concurrent Coordination Conflict");
        detail.setType(URI.create("urn:bronx:ai:error:concurrent-conflict"));
        return detail;
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ProblemDetail handleOptimisticLockConflict(ObjectOptimisticLockingFailureException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "Concurrent modification detected on agent run; please fetch latest state and retry"
        );
        detail.setTitle("Concurrent State Conflict");
        detail.setType(URI.create("urn:bronx:ai:error:concurrent-conflict"));
        return detail;
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        detail.setTitle("Forbidden");
        detail.setType(URI.create("urn:bronx:ai:error:forbidden"));
        return detail;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ProblemDetail handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONTENT_TOO_LARGE,
                "Uploaded file exceeds maximum allowed size"
        );
        detail.setTitle("Payload Too Large");
        detail.setType(URI.create("urn:bronx:ai:error:file-too-large"));
        return detail;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        List<String> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .toList();
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                "Request validation failed"
        );
        detail.setTitle("Validation Error");
        detail.setType(URI.create("urn:bronx:ai:error:validation"));
        detail.setProperty("errors", fieldErrors);
        return detail;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setTitle("Invalid Request");
        detail.setType(URI.create("urn:bronx:ai:error:invalid-request"));
        return detail;
    }

    @ExceptionHandler(EmbeddingService.EmbeddingException.class)
    public ProblemDetail handleEmbeddingFailure(EmbeddingService.EmbeddingException ex) {
        log.atWarn().setCause(ex).log("Embedding provider failure translated to 503");
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Embedding service is temporarily unavailable"
        );
        detail.setTitle("Embedding Service Unavailable");
        detail.setType(URI.create("urn:bronx:ai:error:embedding-unavailable"));
        return detail;
    }

    @ExceptionHandler(ModelRoutingService.ModelUnavailableException.class)
    public ProblemDetail handleModelUnavailable(ModelRoutingService.ModelUnavailableException ex) {
        log.atWarn().setCause(ex).log("Chat model provider unavailable translated to 503");
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "LLM chat provider is temporarily unavailable"
        );
        detail.setTitle("LLM Provider Unavailable");
        detail.setType(URI.create("urn:bronx:ai:error:llm-unavailable"));
        return detail;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGeneric(Exception ex) {
        log.atError().setCause(ex).log("Unhandled exception in API layer");
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "An unexpected internal error occurred"
        );
        detail.setTitle("Internal Server Error");
        detail.setType(URI.create("urn:bronx:ai:error:internal"));
        return detail;
    }
}
