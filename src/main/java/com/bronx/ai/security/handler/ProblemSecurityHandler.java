package com.bronx.ai.security.handler;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;

/**
 * Emits consistent RFC 7807 {@link ProblemDetail} JSON responses for {@code 401 Unauthorized}
 * and {@code 403 Forbidden} filter-chain rejections and records HTTP access denials.
 */
@Component
public class ProblemSecurityHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final JsonMapper jsonMapper;
    private final AuditLogService auditLogService;

    public ProblemSecurityHandler(JsonMapper jsonMapper, AuditLogService auditLogService) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException)
            throws IOException {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.UNAUTHORIZED, "Authentication required with a valid access token");
        detail.setTitle("Unauthorized");
        detail.setType(URI.create("urn:bronx:ai:error:unauthorized"));
        detail.setInstance(URI.create(request.getRequestURI()));
        writeProblem(response, HttpStatus.UNAUTHORIZED, detail);
    }

    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException accessDeniedException)
            throws IOException {
        if (TenantContextHolder.isPresent()) {
            TenantContext tenant = TenantContextHolder.get();
            auditLogService.recordEvent(
                    tenant.companyId(),
                    tenant.userId(),
                    null,
                    "HTTP_ACCESS_DENIED",
                    "http_endpoint",
                    request.getRequestURI(),
                    AuditOutcome.DENIED,
                    tenant.clientIp(),
                    Map.of("method", request.getMethod()));
        }
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.FORBIDDEN, "You do not have permission to access this resource");
        detail.setTitle("Forbidden");
        detail.setType(URI.create("urn:bronx:ai:error:forbidden"));
        detail.setInstance(URI.create(request.getRequestURI()));
        writeProblem(response, HttpStatus.FORBIDDEN, detail);
    }

    private void writeProblem(HttpServletResponse response, HttpStatus status, ProblemDetail detail)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write(jsonMapper.writeValueAsString(detail));
    }
}
