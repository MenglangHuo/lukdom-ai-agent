package com.bronx.ai.agent.service;

import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import java.lang.reflect.Field;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentStateMachineTest {

    @Test
    void allowsExpectedForwardLifecycleAndFailureTransitions() {
        assertThat(AgentRunState.NEW.canTransitionTo(AgentRunState.PLANNING)).isTrue();
        assertThat(AgentRunState.PLANNING.canTransitionTo(AgentRunState.WAITING_APPROVAL)).isTrue();
        assertThat(AgentRunState.PLANNING.canTransitionTo(AgentRunState.EXECUTING)).isTrue();
        assertThat(AgentRunState.WAITING_APPROVAL.canTransitionTo(AgentRunState.EXECUTING)).isTrue();
        assertThat(AgentRunState.EXECUTING.canTransitionTo(AgentRunState.VERIFYING)).isTrue();
        assertThat(AgentRunState.VERIFYING.canTransitionTo(AgentRunState.COMPLETED)).isTrue();
        assertThat(AgentRunState.EXECUTING.canTransitionTo(AgentRunState.FAILED)).isTrue();
        assertThat(AgentRunState.VERIFYING.canTransitionTo(AgentRunState.FAILED)).isTrue();
    }

    @Test
    void blocksIllegalJumpsAndTerminalMutations() {
        assertThat(AgentRunState.NEW.canTransitionTo(AgentRunState.COMPLETED)).isFalse();
        assertThat(AgentRunState.PLANNING.canTransitionTo(AgentRunState.COMPLETED)).isFalse();
        assertThat(AgentRunState.EXECUTING.canTransitionTo(AgentRunState.COMPLETED)).isFalse();

        assertThat(AgentRunState.COMPLETED.isTerminal()).isTrue();
        assertThat(AgentRunState.COMPLETED.allowedTransitions()).isEmpty();
        assertThat(AgentRunState.FAILED.isTerminal()).isTrue();
        assertThat(AgentRunState.FAILED.allowedTransitions()).isEmpty();
    }

    @Test
    void identifiesRecoverableStatesAccurately() {
        assertThat(AgentRunState.PLANNING.isRecoverable()).isTrue();
        assertThat(AgentRunState.EXECUTING.isRecoverable()).isTrue();
        assertThat(AgentRunState.VERIFYING.isRecoverable()).isTrue();

        assertThat(AgentRunState.COMPLETED.isRecoverable()).isFalse();
        assertThat(AgentRunState.FAILED.isRecoverable()).isFalse();
        assertThat(AgentRunState.WAITING_APPROVAL.isRecoverable()).isFalse();
    }

    @Test
    void createsAndCompletesStandaloneToolRunSafely() throws Exception {
        AiAgentRunRepository repo = mock(AiAgentRunRepository.class);
        TransactionTemplate txTemplate = immediateTxTemplate();
        AgentStateMachine stateMachine = new AgentStateMachine(repo, txTemplate, JsonMapper.builder().build());

        UUID runId = UUID.randomUUID();
        when(repo.saveAndFlush(any(AiAgentRun.class))).thenAnswer(inv -> {
            AiAgentRun entity = inv.getArgument(0);
            if (entity.getId() == null) {
                setEntityId(entity, runId);
            }
            return entity;
        });

        UUID createdId = stateMachine.startStandaloneToolRun(
                101L, 1001L, "getCustomerById", "{\"customerId\":10}");
        assertThat(createdId).isEqualTo(runId);

        ArgumentCaptor<AiAgentRun> createdCaptor = ArgumentCaptor.forClass(AiAgentRun.class);
        verify(repo).saveAndFlush(createdCaptor.capture());
        AiAgentRun persisted = createdCaptor.getValue();
        assertThat(persisted.getState()).isEqualTo(AgentRunState.EXECUTING);
        assertThat(persisted.getToolCallCount()).isEqualTo(1);
        assertThat(persisted.getIntent()).isEqualTo("getCustomerById");
        assertThat(stateMachine.isStandaloneToolRunPayload(persisted.getRequestPayload())).isTrue();
        assertThat(stateMachine.isStandaloneToolRunPayload("{\"query\":\"hello\"}")).isFalse();

        when(repo.findByIdAndCompanyId(runId, 101L)).thenReturn(Optional.of(persisted));
        stateMachine.finishStandaloneToolRun(runId, 101L, true, "{\"id\":10}", null);
        assertThat(persisted.getState()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(persisted.getCompletedAt()).isNotNull();

        // Idempotent when already terminal
        stateMachine.finishStandaloneToolRun(runId, 101L, false, null, "late error");
        assertThat(persisted.getState()).isEqualTo(AgentRunState.COMPLETED);
        verify(repo, never()).save(any());
    }

    @Test
    void recordsTerminalStandaloneToolRunDirectlyInFailedState() throws Exception {
        AiAgentRunRepository repo = mock(AiAgentRunRepository.class);
        TransactionTemplate txTemplate = immediateTxTemplate();
        AgentStateMachine stateMachine = new AgentStateMachine(repo, txTemplate, JsonMapper.builder().build());

        UUID runId = UUID.randomUUID();
        when(repo.saveAndFlush(any(AiAgentRun.class))).thenAnswer(inv -> {
            AiAgentRun entity = inv.getArgument(0);
            setEntityId(entity, runId);
            return entity;
        });

        UUID createdId = stateMachine.recordTerminalStandaloneToolRun(
                101L, 1001L, "createOrder", "{\"id\":1}", "RBAC denied");
        assertThat(createdId).isEqualTo(runId);

        ArgumentCaptor<AiAgentRun> captor = ArgumentCaptor.forClass(AiAgentRun.class);
        verify(repo).saveAndFlush(captor.capture());
        AiAgentRun saved = captor.getValue();
        assertThat(saved.getState()).isEqualTo(AgentRunState.FAILED);
        assertThat(saved.getErrorMessage()).isEqualTo("RBAC denied");
        assertThat(saved.getCompletedAt()).isNotNull();
    }

    private static void setEntityId(AiAgentRun entity, UUID id) throws Exception {
        Field idField = AiAgentRun.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
    }

    @SuppressWarnings("unchecked")
    private static TransactionTemplate immediateTxTemplate() {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        doAnswer(inv -> {
            Consumer<TransactionStatus> cb = inv.getArgument(0);
            cb.accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
        return tx;
    }
}
