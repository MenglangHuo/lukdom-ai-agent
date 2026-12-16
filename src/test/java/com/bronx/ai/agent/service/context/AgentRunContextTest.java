package com.bronx.ai.agent.service.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AgentRunContextTest {

    @AfterEach
    void cleanupThreadLocal() {
        AgentRunContextHolder.clear();
    }

    @Test
    void replaysCompletedToolOutputsInOrderAndClearsThreadLocal() {
        UUID runId = UUID.randomUUID();
        UUID exec1 = UUID.randomUUID();
        UUID exec2 = UUID.randomUUID();

        AgentRunContext ctx = new AgentRunContext(
                runId,
                101L,
                1001L,
                List.of(
                        new AgentRunContext.ReplayedEntry(exec1, "createDraftOrder", "{\"a\": 1, \"id\": 1}", "{\"orderId\":901}"),
                        new AgentRunContext.ReplayedEntry(exec2, "createDraftOrder", "{\"a\":1,\"id\":1}", "{\"orderId\":902}")
                ),
                JsonMapper.builder().build()
        );
        AgentRunContextHolder.set(ctx);

        assertThat(AgentRunContextHolder.getOptional()).contains(ctx);
        assertThat(ctx.consumeReplay("createDraftOrder", "{\"id\":1,\"a\":1}"))
                .isPresent()
                .get()
                .satisfies(r -> {
                    assertThat(r.executionId()).isEqualTo(exec1);
                    assertThat(r.responsePayloadJson()).isEqualTo("{\"orderId\":901}");
                });
        assertThat(ctx.consumeReplay("createDraftOrder", "{\"id\":1,\"a\":1}"))
                .isPresent()
                .get()
                .satisfies(r -> assertThat(r.executionId()).isEqualTo(exec2));
        assertThat(ctx.consumeReplay("createDraftOrder", "{\"id\":1,\"a\":1}")).isEmpty();

        AgentRunContextHolder.clear();
        assertThat(AgentRunContextHolder.getOptional()).isEmpty();
    }
}
