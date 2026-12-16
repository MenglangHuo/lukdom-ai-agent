package com.bronx.ai.security.context;

import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.filter.BronxJwtAuthFilter;

/**
 * Thread-local store for the authenticated {@link TenantContext}.
 *
 * <p>Uses {@link InheritableThreadLocal} so that child threads (e.g. virtual-thread
 * executors spawned from a request thread) inherit the caller's context automatically.
 *
 * <p>The filter layer ({@link BronxJwtAuthFilter}) is responsible for calling
 * {@link #set(TenantContext)} on request entry and {@link #clear()} in a {@code finally}
 * block on request exit.  Application code must never call {@link #set} or {@link #clear}.
 */
public final class TenantContextHolder {

    private static final InheritableThreadLocal<TenantContext> HOLDER =
            new InheritableThreadLocal<>();

    private TenantContextHolder() {
        // utility class — no instances
    }

    /**
     * Binds {@code ctx} to the current thread.
     *
     * @param ctx the tenant context to store; must not be {@code null}
     */
    public static void set(TenantContext ctx) {
        if (ctx == null) {
            throw new IllegalArgumentException("TenantContext must not be null");
        }
        HOLDER.set(ctx);
    }

    /**
     * Returns the {@link TenantContext} bound to the current thread.
     *
     * @throws IllegalStateException if no context is present (unauthenticated thread)
     */
    public static TenantContext get() {
        TenantContext ctx = HOLDER.get();
        if (ctx == null) {
            throw new IllegalStateException(
                    "No TenantContext bound to the current thread — request is not authenticated");
        }
        return ctx;
    }

    /**
     * Clears the context from the current thread.  Always call this in a {@code finally}
     * block to prevent context leakage between pooled threads.
     */
    public static void clear() {
        HOLDER.remove();
    }

    /**
     * @return {@code true} if a context is currently bound to this thread
     */
    public static boolean isPresent() {
        return HOLDER.get() != null;
    }
}
