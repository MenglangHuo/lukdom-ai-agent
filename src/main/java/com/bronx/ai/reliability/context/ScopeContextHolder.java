package com.bronx.ai.reliability.context;

import com.bronx.ai.reliability.dto.ScopePolicyContext;

/**
 * Thread-local holder binding the active {@link ScopePolicyContext} to tool execution calls.
 */
public final class ScopeContextHolder {

    private static final ThreadLocal<ScopePolicyContext> CURRENT = new ThreadLocal<>();

    private ScopeContextHolder() {}

    public static void set(ScopePolicyContext context) {
        CURRENT.set(context);
    }

    public static ScopePolicyContext getOrNull() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
