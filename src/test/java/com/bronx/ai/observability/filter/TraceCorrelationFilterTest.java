package com.bronx.ai.observability.filter;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import com.bronx.ai.observability.dto.CorrelationContext;
import com.bronx.ai.observability.context.CorrelationContextHolder;

class TraceCorrelationFilterTest {

    @AfterEach
    void cleanMdc() {
        CorrelationContextHolder.clear();
    }

    @Test
    void preservesValidExplicitTraceIdPropagatesMdcAndClearsAfterRequest() throws Exception {
        TraceCorrelationFilter filter = new TraceCorrelationFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/agent/runs");
        request.addHeader(TraceCorrelationFilter.TRACE_ID_HEADER, "trace-prod-2026-0001");
        MockHttpServletResponse response = new MockHttpServletResponse();

        final String[] insideMdcTrace = new String[1];
        FilterChain chain = (req, res) -> insideMdcTrace[0] = MDC.get(CorrelationContextHolder.MDC_TRACE_ID);

        filter.doFilter(request, response, chain);

        assertThat(insideMdcTrace[0]).isEqualTo("trace-prod-2026-0001");
        assertThat(response.getHeader(TraceCorrelationFilter.TRACE_ID_HEADER))
                .isEqualTo("trace-prod-2026-0001");
        assertThat(MDC.get(CorrelationContextHolder.MDC_TRACE_ID)).isNull();
        assertThat(CorrelationContextHolder.getOrNull()).isNull();
    }

    @Test
    void extractsW3cTraceparentAndRejectsHeaderInjectionCharacters() throws Exception {
        TraceCorrelationFilter filter = new TraceCorrelationFilter();
        MockHttpServletRequest traceparentReq = new MockHttpServletRequest("GET", "/api/v1/agent/runs");
        traceparentReq.addHeader(
                TraceCorrelationFilter.TRACEPARENT_HEADER,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        traceparentReq.addHeader(TraceCorrelationFilter.TRACE_ID_HEADER, "bad\r\ninjected-header");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(traceparentReq, response, (req, res) -> {});

        assertThat(response.getHeader(TraceCorrelationFilter.TRACE_ID_HEADER))
                .isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    }

    @Test
    void bindRunAndRestoreRestoresPreviousCorrelationCleanly() {
        CorrelationContextHolder.set(new CorrelationContext("trace-root-1234", 5L, 9L, null, null));
        UUID runId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();

        CorrelationContext prev = CorrelationContextHolder.bindRun(5L, 9L, runId, convId);
        assertThat(MDC.get(CorrelationContextHolder.MDC_RUN_ID)).isEqualTo(runId.toString());
        assertThat(MDC.get(CorrelationContextHolder.MDC_CONVERSATION_ID)).isEqualTo(convId.toString());
        assertThat(MDC.get(CorrelationContextHolder.MDC_COMPANY_ID)).isEqualTo("5");

        CorrelationContextHolder.restore(prev);
        assertThat(MDC.get(CorrelationContextHolder.MDC_RUN_ID)).isNull();
        assertThat(MDC.get(CorrelationContextHolder.MDC_TRACE_ID)).isEqualTo("trace-root-1234");
    }
}
