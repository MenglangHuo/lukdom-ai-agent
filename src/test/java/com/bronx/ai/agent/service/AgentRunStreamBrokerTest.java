package com.bronx.ai.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bronx.ai.agent.dto.AgentRunEventDto;
import com.bronx.ai.agent.enums.AgentRunState;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Unit tests verifying tenant isolation and terminal cleanup in {@link AgentRunStreamBroker}.
 */
class AgentRunStreamBrokerTest {

    @Test
    void scopesSubscriptionsByCompanyAndCleansUpAfterTerminalEvent() {
        AgentRunStreamBroker broker = new AgentRunStreamBroker();
        UUID runId = UUID.randomUUID();

        SseEmitter emitter101 = broker.register(101L, runId, 10_000L);
        SseEmitter emitter202 = broker.register(202L, runId, 10_000L);
        assertThat(emitter101).isNotNull();
        assertThat(emitter202).isNotNull();
        assertThat(broker.activeSubscriberCount(101L, runId)).isEqualTo(1);
        assertThat(broker.activeSubscriberCount(202L, runId)).isEqualTo(1);

        broker.publish(
                new AgentRunEventDto(
                        runId,
                        101L,
                        "step.completed",
                        AgentRunState.EXECUTING,
                        "PLAN",
                        "Planned",
                        null,
                        null,
                        Instant.now()));
        assertThat(broker.activeSubscriberCount(101L, runId)).isEqualTo(1);
        assertThat(broker.activeSubscriberCount(202L, runId)).isEqualTo(1);

        broker.publish(
                new AgentRunEventDto(
                        runId,
                        101L,
                        "run.completed",
                        AgentRunState.COMPLETED,
                        null,
                        "Done",
                        null,
                        null,
                        Instant.now()));
        assertThat(broker.activeSubscriberCount(101L, runId)).isZero();
        assertThat(broker.activeSubscriberCount(202L, runId)).isEqualTo(1);
    }
}
