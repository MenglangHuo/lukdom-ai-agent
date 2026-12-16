package com.bronx.ai.agent.service.context;

import java.util.Optional;

/**
 * ThreadLocal holder for the currently executing {@link AgentRunContext}.
 * Always cleared in a {@code finally} block by {@code AgentOrchestrator}.
 */
public final class AgentRunContextHolder {

    private static final ThreadLocal<AgentRunContext> CONTEXT = new ThreadLocal<>();

    private AgentRunContextHolder() {}

    public static void set(AgentRunContext context) {
        CONTEXT.set(context);
    }

    public static Optional<AgentRunContext> getOptional() {
        return Optional.ofNullable(CONTEXT.get());
    }

    public static void clear() {
        CONTEXT.remove();
    }
}
