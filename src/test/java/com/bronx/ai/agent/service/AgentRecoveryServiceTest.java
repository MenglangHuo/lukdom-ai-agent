package com.bronx.ai.agent.service;

import com.bronx.ai.agent.config.AgentProperties;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentRecoveryServiceTest {

    @Test
    void staleStandaloneToolRunIsMarkedFailedWithoutCallingOrchestrator() throws Exception {
        AgentStateMachine stateMachine = mock(AgentStateMachine.class);
        AiAgentRunRepository runRepository = mock(AiAgentRunRepository.class);
        AgentOrchestrator orchestrator = mock(AgentOrchestrator.class);
        AgentProperties properties = new AgentProperties(6, 120, true, 60_000L);

        AgentRecoveryService recoveryService = new AgentRecoveryService(
                stateMachine, runRepository, orchestrator, properties);

        UUID runId = UUID.randomUUID();
        AiAgentRun staleStandalone = new AiAgentRun(
                101L, 1001L, null, null, "{\"standaloneTool\":true,\"toolName\":\"getCustomerById\"}");
        Field idField = AiAgentRun.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(staleStandalone, runId);
        staleStandalone.setState(AgentRunState.EXECUTING);

        when(runRepository.findStaleRecoverableRunsBefore(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(staleStandalone));
        when(stateMachine.isStandaloneToolRunPayload(staleStandalone.getRequestPayload()))
                .thenReturn(true);

        int recovered = recoveryService.recoverStaleRunsBatch(10);

        assertThat(recovered).isZero();
        verify(stateMachine).markFailedSafely(
                eq(runId), eq(101L), eq("Standalone tool execution interrupted before completion"));
        verify(orchestrator, never()).resumeRun(any());
    }
}
