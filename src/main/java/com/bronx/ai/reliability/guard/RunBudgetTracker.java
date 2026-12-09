package com.bronx.ai.reliability.guard;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-run mutable budget and cycle-detection state tracked during an active agent execution.
 */
public final class RunBudgetTracker {

    private final UUID runId;
    private final long companyId;
    private final int maxIterations;
    private final int maxToolCalls;
    private final int maxDuplicateCalls;
    private final int maxTokenBudget;
    private final Instant deadline;

    private final AtomicInteger iterations = new AtomicInteger(0);
    private final AtomicInteger toolCalls = new AtomicInteger(0);
    private final AtomicInteger totalTokens = new AtomicInteger(0);
    private final ConcurrentHashMap<String, Integer> signatureCounts = new ConcurrentHashMap<>();
    private final AtomicReference<LoopGuardException> trippedException = new AtomicReference<>();

    public RunBudgetTracker(
            UUID runId,
            long companyId,
            int maxIterations,
            int maxToolCalls,
            int maxDuplicateCalls,
            int maxTokenBudget,
            Instant deadline) {
        this.runId = runId;
        this.companyId = companyId;
        this.maxIterations = maxIterations;
        this.maxToolCalls = maxToolCalls;
        this.maxDuplicateCalls = maxDuplicateCalls;
        this.maxTokenBudget = maxTokenBudget;
        this.deadline = deadline;
    }

    public UUID runId() {
        return runId;
    }

    public long companyId() {
        return companyId;
    }

    public int maxIterations() {
        return maxIterations;
    }

    public int maxToolCalls() {
        return maxToolCalls;
    }

    public int maxDuplicateCalls() {
        return maxDuplicateCalls;
    }

    public int maxTokenBudget() {
        return maxTokenBudget;
    }

    public Instant deadline() {
        return deadline;
    }

    int incrementAndGetIterations() {
        return iterations.incrementAndGet();
    }

    int currentIterations() {
        return iterations.get();
    }

    int incrementAndGetToolCalls() {
        return toolCalls.incrementAndGet();
    }

    int currentToolCalls() {
        return toolCalls.get();
    }

    int addAndGetTokens(int tokens) {
        if (tokens <= 0) {
            return totalTokens.get();
        }
        return totalTokens.addAndGet(tokens);
    }

    int currentTokens() {
        return totalTokens.get();
    }

    int incrementSignatureCount(String signature) {
        return signatureCounts.merge(signature, 1, Integer::sum);
    }

    LoopGuardException trippedException() {
        return trippedException.get();
    }

    void markTripped(LoopGuardException ex) {
        trippedException.compareAndSet(null, ex);
    }
}
