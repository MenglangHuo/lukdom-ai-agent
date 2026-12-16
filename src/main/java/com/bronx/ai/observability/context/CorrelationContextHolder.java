package com.bronx.ai.observability.context;

import org.slf4j.MDC;

import java.util.UUID;
import com.bronx.ai.observability.dto.CorrelationContext;

/**
 * ThreadLocal + SLF4J {@link MDC} holder propagating {@code traceId}, {@code companyId},
 * {@code userId}, {@code runId}, and {@code conversationId} safely across layers.
 */
public final class CorrelationContextHolder {

    public static final String MDC_TRACE_ID = "traceId";
    public static final String MDC_COMPANY_ID = "companyId";
    public static final String MDC_USER_ID = "userId";
    public static final String MDC_RUN_ID = "runId";
    public static final String MDC_CONVERSATION_ID = "conversationId";

    private static final ThreadLocal<CorrelationContext> HOLDER = new ThreadLocal<>();

    private CorrelationContextHolder() {}

    public static void set(CorrelationContext context) {
        if (context == null) {
            clear();
            return;
        }
        HOLDER.set(context);
        syncMdc(context);
    }

    public static CorrelationContext getOrNull() {
        return HOLDER.get();
    }

    public static String currentTraceIdOrNull() {
        CorrelationContext ctx = HOLDER.get();
        if (ctx != null && ctx.traceId() != null && !ctx.traceId().isBlank()) {
            return ctx.traceId();
        }
        String mdcTraceId = MDC.get(MDC_TRACE_ID);
        return (mdcTraceId != null && !mdcTraceId.isBlank()) ? mdcTraceId : null;
    }

    public static CorrelationContext bindTenant(long companyId, long userId) {
        CorrelationContext existing = HOLDER.get();
        CorrelationContext updated = existing != null
                ? existing.withTenant(companyId, userId)
                : new CorrelationContext(currentTraceIdOrNull(), companyId, userId, null, null);
        set(updated);
        return existing;
    }

    public static CorrelationContext bindRun(
            long companyId,
            long userId,
            UUID runId,
            UUID conversationId
    ) {
        CorrelationContext existing = HOLDER.get();
        String traceId = existing != null && existing.traceId() != null
                ? existing.traceId()
                : currentTraceIdOrNull();
        if (traceId == null) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        CorrelationContext updated = new CorrelationContext(
                traceId,
                companyId,
                userId,
                runId,
                conversationId != null
                        ? conversationId
                        : (existing != null ? existing.conversationId() : null));
        set(updated);
        return existing;
    }

    public static void restore(CorrelationContext previous) {
        if (previous == null) {
            clear();
        } else {
            set(previous);
        }
    }

    public static void clear() {
        HOLDER.remove();
        MDC.remove(MDC_TRACE_ID);
        MDC.remove(MDC_COMPANY_ID);
        MDC.remove(MDC_USER_ID);
        MDC.remove(MDC_RUN_ID);
        MDC.remove(MDC_CONVERSATION_ID);
    }

    private static void syncMdc(CorrelationContext context) {
        putOrRemove(MDC_TRACE_ID, context.traceId());
        putOrRemove(MDC_COMPANY_ID, context.companyId() != null ? context.companyId().toString() : null);
        putOrRemove(MDC_USER_ID, context.userId() != null ? context.userId().toString() : null);
        putOrRemove(MDC_RUN_ID, context.runId() != null ? context.runId().toString() : null);
        putOrRemove(
                MDC_CONVERSATION_ID,
                context.conversationId() != null ? context.conversationId().toString() : null);
    }

    private static void putOrRemove(String key, String value) {
        if (value != null && !value.isBlank()) {
            MDC.put(key, value);
        } else {
            MDC.remove(key);
        }
    }
}
