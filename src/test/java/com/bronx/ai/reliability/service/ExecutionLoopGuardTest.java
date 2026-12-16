package com.bronx.ai.reliability.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.reliability.config.LoopGuardProperties;
import com.bronx.ai.reliability.enums.LoopStopReason;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.reliability.context.LoopGuardContextHolder;

class ExecutionLoopGuardTest {

    @AfterEach
    void cleanup() {
        LoopGuardContextHolder.clear();
    }

    @Test
    void detectsDuplicateToolLoopEvenWithReorderedJsonKeys() {
        ExecutionLoopGuard guard =
                new ExecutionLoopGuard(
                        new LoopGuardProperties(12, 2, 32000, 45),
                        JsonMapper.builder().build(),
                        Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC));
        guard.openTracker(UUID.randomUUID(), 101L, 6);

        guard.beforeToolCall("searchCustomers", "{\"query\":\"acme\",\"page\":0}");
        guard.beforeToolCall("searchCustomers", "{\"page\": 0, \"query\": \"acme\"}");

        assertThatThrownBy(
                        () ->
                                guard.beforeToolCall(
                                        "searchCustomers", "{\"query\":\"acme\",  \"page\":0}"))
                .isInstanceOf(LoopGuardException.class)
                .satisfies(
                        ex -> {
                            LoopGuardException lg = (LoopGuardException) ex;
                            assertThat(lg.getReason()).isEqualTo(LoopStopReason.DUPLICATE_TOOL_LOOP);
                            assertThat(lg.getToolCallsCompleted()).isEqualTo(3);
                        });
    }

    @Test
    void enforcesMaxIterationsMaxToolCallsTokenBudgetAndTimeout() {
        AtomicReference<Instant> nowRef =
                new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
        Clock mutableClock =
                new Clock() {
                    @Override
                    public java.time.ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return nowRef.get();
                    }
                };

        ExecutionLoopGuard guard =
                new ExecutionLoopGuard(
                        new LoopGuardProperties(2, 5, 500, 10),
                        JsonMapper.builder().build(),
                        mutableClock);

        // 1. Max iterations exceeded
        guard.openTracker(UUID.randomUUID(), 101L, 2);
        guard.beforeLlmTurn();
        guard.beforeLlmTurn();
        assertThatThrownBy(guard::beforeLlmTurn)
                .isInstanceOf(LoopGuardException.class)
                .extracting(e -> ((LoopGuardException) e).getReason())
                .isEqualTo(LoopStopReason.MAX_ITERATIONS_EXCEEDED);
        LoopGuardContextHolder.clear();

        // 2. Max tool calls exceeded (distinct calls)
        guard.openTracker(UUID.randomUUID(), 101L, 6);
        guard.beforeToolCall("getCustomerById", "{\"customerId\":1}");
        guard.beforeToolCall("getCustomerById", "{\"customerId\":2}");
        assertThatThrownBy(() -> guard.beforeToolCall("getCustomerById", "{\"customerId\":3}"))
                .isInstanceOf(LoopGuardException.class)
                .extracting(e -> ((LoopGuardException) e).getReason())
                .isEqualTo(LoopStopReason.MAX_TOOL_CALLS_EXCEEDED);
        LoopGuardContextHolder.clear();

        // 3. Token budget exceeded
        guard.openTracker(UUID.randomUUID(), 101L, 6);
        guard.recordLlmTokens(350);
        assertThatThrownBy(() -> guard.recordLlmTokens(200))
                .isInstanceOf(LoopGuardException.class)
                .extracting(e -> ((LoopGuardException) e).getReason())
                .isEqualTo(LoopStopReason.TOKEN_BUDGET_EXCEEDED);
        LoopGuardContextHolder.clear();

        // 4. Wall-clock timeout exceeded
        guard.openTracker(UUID.randomUUID(), 101L, 6);
        nowRef.set(Instant.parse("2026-12-09T10:00:11Z"));
        assertThatThrownBy(guard::beforeLlmTurn)
                .isInstanceOf(LoopGuardException.class)
                .extracting(e -> ((LoopGuardException) e).getReason())
                .isEqualTo(LoopStopReason.RUN_TIMEOUT_EXCEEDED);
    }
}
