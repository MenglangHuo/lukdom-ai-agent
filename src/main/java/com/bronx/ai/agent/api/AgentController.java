package com.bronx.ai.agent.api;

import com.bronx.ai.agent.api.dto.AgentRunResponse;
import com.bronx.ai.agent.api.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.domain.AgentRunState;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

/**
 * Thin HTTP router for durable agent runs and checkpoint inspection.
 */
@RestController
@RequestMapping("/api/v1/agent/runs")
public class AgentController {

    private final AgentApplicationService agentApplicationService;

    public AgentController(AgentApplicationService agentApplicationService) {
        this.agentApplicationService = agentApplicationService;
    }

    @PostMapping
    public ResponseEntity<AgentRunResponse> submitRun(
            @Valid @RequestBody SubmitAgentRunRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String headerIdempotencyKey
    ) {
        AgentRunResponse response = agentApplicationService.submitRun(request, headerIdempotencyKey);
        if (response.replayed()) {
            return ResponseEntity.ok(response);
        }
        if (response.state() == AgentRunState.WAITING_APPROVAL) {
            return ResponseEntity
                    .accepted()
                    .location(URI.create("/api/v1/agent/runs/" + response.id()))
                    .body(response);
        }
        return ResponseEntity
                .created(URI.create("/api/v1/agent/runs/" + response.id()))
                .body(response);
    }

    @GetMapping
    public Page<AgentRunResponse> listRuns(@PageableDefault(size = 20) Pageable pageable) {
        return agentApplicationService.listRuns(pageable);
    }

    @GetMapping("/{runId}")
    public AgentRunResponse getRun(@PathVariable UUID runId) {
        return agentApplicationService.getRun(runId);
    }

    @PostMapping("/{runId}/resume")
    public AgentRunResponse resumeRun(@PathVariable UUID runId) {
        return agentApplicationService.resumeRun(runId);
    }
}
