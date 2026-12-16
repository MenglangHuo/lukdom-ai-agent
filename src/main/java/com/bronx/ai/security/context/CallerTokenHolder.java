package com.bronx.ai.security.context;

import com.bronx.ai.security.filter.BronxJwtAuthFilter;

/**
 * Thread-local holder for the verified inbound raw JWT token so downstream
 * {@code BronxCrmClient} calls can propagate the caller's identity to Bronx CRM.
 *
 * <p>Managed exclusively by {@link BronxJwtAuthFilter} and always cleared in a
 * {@code finally} block. Never log or serialize the value returned by this holder.</p>
 */
public final class CallerTokenHolder {

    private static final InheritableThreadLocal<String> HOLDER = new InheritableThreadLocal<>();

    private CallerTokenHolder() {
    }

    public static void set(String rawJwt) {
        if (rawJwt != null && !rawJwt.isBlank()) {
            HOLDER.set(rawJwt);
        }
    }

    public static String getOrNull() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
