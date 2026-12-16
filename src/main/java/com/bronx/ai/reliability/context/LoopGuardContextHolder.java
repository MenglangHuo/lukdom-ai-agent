package com.bronx.ai.reliability.context;

import com.bronx.ai.reliability.dto.RunBudgetTracker;

/**
 * Thread-local holder binding the active {@link RunBudgetTracker} to advisor and tool calls.
 */
public final class LoopGuardContextHolder {

    private static final ThreadLocal<RunBudgetTracker> CURRENT = new ThreadLocal<>();

    private LoopGuardContextHolder() {}

    public static void set(RunBudgetTracker tracker) {
        CURRENT.set(tracker);
    }

    public static RunBudgetTracker getOrNull() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
