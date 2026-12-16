package com.bronx.ai.agent.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentRunEventDto;
import com.bronx.ai.agent.dto.AgentRunResponse;
import com.bronx.ai.agent.dto.RunResponseSnapshot;
import com.bronx.ai.agent.dto.SubmitAgentRunCommand;
import com.bronx.ai.agent.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentStepStatus;
import com.bronx.ai.agent.enums.AgentStepType;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.agent.service.StepCheckpointService;
import com.bronx.ai.security.dto.TenantContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AgentRunMapperTest {

    private StepCheckpointService checkpointService;
    private AgentRunMapper mapper;

    @BeforeEach
    void setUp() {
        checkpointService = mock(StepCheckpointService.class);
        mapper = new AgentRunMapper(checkpointService, JsonMapper.builder().build());
    }

    @Test
    void mapsSubmitCommandAndNormalizesHeaderIdempotencyKeyPrecedence() {
        TenantContext tenant = new TenantContext(101L, 55L, "user@bronx.test", Set.of("ORDER:READ"));
        UUID convId = UUID.randomUUID();
        SubmitAgentRunRequest request = new SubmitAgentRunRequest(
                "Check order #10", convId, "body-key", true, 5, true, true, null);

        String effectiveKey = mapper.resolveIdempotencyKey(request.idempotencyKey(), "  header-key  ");
        SubmitAgentRunCommand command = mapper.toSubmitCommand(tenant, request, effectiveKey);

        assertThat(effectiveKey).isEqualTo("header-key");
        assertThat(command.companyId()).isEqualTo(101L);
        assertThat(command.userId()).isEqualTo(55L);
        assertThat(command.conversationId()).isEqualTo(convId);
        assertThat(command.createConversation()).isTrue();
        assertThat(command.confirmScopeChange()).isTrue();
        assertThat(command.idempotencyKey()).isEqualTo("header-key");
    }

    @Test
    void mapsRunResponseWithOptionalStepsAndTerminalSseEvents() {
        AiAgentRun run = new AiAgentRun(101L, 55L, null, "idem-1", "{}");
        run.setState(AgentRunState.WAITING_APPROVAL);
        run.setVerificationStatus(AgentVerificationStatus.PENDING);
        UUID approvalId = UUID.randomUUID();
        RunResponseSnapshot snapshot = new RunResponseSnapshot(
                "Approval needed",
                "hitl-approval",
                "escalation-gate",
                List.of(),
                List.of(),
                List.of(),
                0,
                0,
                "Awaiting human approval",
                approvalId);
        run.setResponsePayload(mapper.toJson(snapshot));

        AgentRunResponse summaryWithoutSteps = mapper.toResponse(run, false, false);
        assertThat(summaryWithoutSteps.steps()).isEmpty();
        assertThat(summaryWithoutSteps.pendingApprovalId()).isEqualTo(approvalId);
        verifyNoInteractions(checkpointService);

        when(checkpointService.listStepsForRun(run.getId(), 101L))
                .thenReturn(List.of(new AiAgentStep(
                        101L, run.getId(), 1, AgentStepType.PLAN, AgentStepStatus.COMPLETED, "{}")));

        AgentRunResponse detailed = mapper.toResponse(run, true, true);
        assertThat(detailed.replayed()).isTrue();
        assertThat(detailed.steps()).hasSize(1);
        assertThat(detailed.steps().getFirst().stepType()).isEqualTo(AgentStepType.PLAN);

        AgentRunEventDto event = mapper.toTerminalEvent(detailed);
        assertThat(event.eventType()).isEqualTo("approval.required");
        assertThat(event.state()).isEqualTo(AgentRunState.WAITING_APPROVAL);
        assertThat(event.pendingApprovalId()).isEqualTo(approvalId);
    }
}
