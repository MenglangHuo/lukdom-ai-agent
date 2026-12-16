package com.bronx.ai.observability.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.bronx.ai.observability.dto.CorrelationContext;
import com.bronx.ai.observability.context.CorrelationContextHolder;

/**
 * Establishes and propagates end-to-end {@code traceId} correlation across HTTP requests,
 * SLF4J MDC logs, {@code X-Trace-Id} response headers, and downstream run/audit/usage persistence.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TraceCorrelationFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String TRACEPARENT_HEADER = "traceparent";

    private static final Pattern SAFE_TRACE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{2}-([0-9a-fA-F]{32})-[0-9a-fA-F]{16}-[0-9a-fA-F]{2}$");

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String traceId = resolveTraceId(request);
        CorrelationContextHolder.set(new CorrelationContext(traceId, null, null, null, null));
        response.setHeader(TRACE_ID_HEADER, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            CorrelationContextHolder.clear();
        }
    }

    static String resolveTraceId(HttpServletRequest request) {
        String explicit = request.getHeader(TRACE_ID_HEADER);
        if (explicit != null) {
            String trimmed = explicit.strip();
            if (SAFE_TRACE_ID_PATTERN.matcher(trimmed).matches()) {
                return trimmed;
            }
        }
        String traceparent = request.getHeader(TRACEPARENT_HEADER);
        if (traceparent != null) {
            Matcher matcher = TRACEPARENT_PATTERN.matcher(traceparent.strip());
            if (matcher.matches()) {
                String extracted = matcher.group(1).toLowerCase();
                if (!"00000000000000000000000000000000".equals(extracted)) {
                    return extracted;
                }
            }
        }
        return UUID.randomUUID().toString().replace("-", "");
    }
}
