package com.bronx.ai.agent.service;

import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Field;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentStateMachineConcurrencyTest {

    @Test
    void transitionExpectedFailsFastWhenAnotherWorkerAlreadyAdvancedState() throws Exception {
        AiAgentRunRepository repo = mock(AiAgentRunRepository.class);
        TransactionTemplate txTemplate = immediateTxTemplate();
        AgentStateMachine stateMachine = new AgentStateMachine(repo, txTemplate, JsonMapper.builder().build());

        UUID runId = UUID.randomUUID();
        AiAgentRun run = new AiAgentRun(1L, 10L, null, "key-1", "{}");
        Field idField = AiAgentRun.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(run, runId);
        run.setState(AgentRunState.EXECUTING);

        when(repo.findByIdAndCompanyId(runId, 1L)).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> stateMachine.transitionExpected(
                runId, 1L, AgentRunState.WAITING_APPROVAL, AgentRunState.FAILED,
                null, null, null, "race"))
                .isInstanceOf(ConcurrentCoordinationException.class)
                .hasMessageContaining("changed state concurrently");
    }

    @Test
    void optimisticLockFailureTranslatesToConcurrentCoordinationException() throws Exception {
        AiAgentRunRepository repo = mock(AiAgentRunRepository.class);
        TransactionTemplate txTemplate = immediateTxTemplate();
        AgentStateMachine stateMachine = new AgentStateMachine(repo, txTemplate, JsonMapper.builder().build());

        UUID runId = UUID.randomUUID();
        AiAgentRun run = new AiAgentRun(1L, 10L, null, "key-2", "{}");
        Field idField = AiAgentRun.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(run, runId);

        when(repo.findByIdAndCompanyId(runId, 1L)).thenReturn(Optional.of(run));
        when(repo.saveAndFlush(run))
                .thenThrow(new ObjectOptimisticLockingFailureException(AiAgentRun.class, runId));

        assertThatThrownBy(() -> stateMachine.transition(
                runId, 1L, AgentRunState.PLANNING, null, null, null, null))
                .isInstanceOf(ConcurrentCoordinationException.class)
                .hasMessageContaining("Concurrent state modification conflict");
    }

    @SuppressWarnings("unchecked")
    private static TransactionTemplate immediateTxTemplate() {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        return tx;
    }
}
