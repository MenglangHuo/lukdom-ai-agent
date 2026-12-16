package com.bronx.ai.reliability.dto;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.bronx.ai.reliability.exception.LoopGuardException;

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

    public int incrementAndGetIterations() {
        return iterations.incrementAndGet();
    }

    public int currentIterations() {
        return iterations.get();
    }

    public int incrementAndGetToolCalls() {
        return toolCalls.incrementAndGet();
    }

    public int currentToolCalls() {
        return toolCalls.get();
    }

    public int addAndGetTokens(int tokens) {
        if (tokens <= 0) {
            return totalTokens.get();
        }
        return totalTokens.addAndGet(tokens);
    }

    public int currentTokens() {
        return totalTokens.get();
    }

    public int incrementSignatureCount(String signature) {
        return signatureCounts.merge(signature, 1, Integer::sum);
    }

    public LoopGuardException trippedException() {
        return trippedException.get();
    }

    public void markTripped(LoopGuardException ex) {
        trippedException.compareAndSet(null, ex);
    }
}
