package com.bronx.ai.reliability.exception;

import com.bronx.ai.reliability.enums.LoopStopReason;

/**
 * Typed fail-stop exception thrown when an agent run hits an execution loop or budget limit.
 */
public class LoopGuardException extends RuntimeException {

    private final LoopStopReason reason;
    private final int iterationsCompleted;
    private final int toolCallsCompleted;
    private final int tokensUsed;

    public LoopGuardException(
            LoopStopReason reason,
            String message,
            int iterationsCompleted,
            int toolCallsCompleted,
            int tokensUsed) {
        super(message);
        this.reason = reason;
        this.iterationsCompleted = iterationsCompleted;
        this.toolCallsCompleted = toolCallsCompleted;
        this.tokensUsed = tokensUsed;
    }

    public LoopStopReason getReason() {
        return reason;
    }

    public int getIterationsCompleted() {
        return iterationsCompleted;
    }

    public int getToolCallsCompleted() {
        return toolCallsCompleted;
    }

    public int getTokensUsed() {
        return tokensUsed;
    }
}
