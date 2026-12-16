package com.bronx.ai.agent.service;

import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.agent.repository.AiAgentRunRepository;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.common.exception.IdempotencyConflictException;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.observability.context.CorrelationContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Enforces finite-state-machine invariants, tenant-scoped idempotency registration,
 * optimistic concurrency safety, trace correlation persistence, and bounded short-transaction
 * updates on {@link AiAgentRun}.
 */
@Service
public class AgentStateMachine {

    private static final Logger log = LoggerFactory.getLogger(AgentStateMachine.class);

    private final AiAgentRunRepository runRepository;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;

    public AgentStateMachine(
            AiAgentRunRepository runRepository,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper
    ) {
        this.runRepository = runRepository;
        this.transactionTemplate = transactionTemplate;
        this.jsonMapper = jsonMapper;
    }

    public record RunCreationOutcome(AiAgentRun run, boolean existingIdempotentReplay) {}

    public RunCreationOutcome findOrCreateRun(
            long companyId,
            long userId,
            UUID conversationId,
            String idempotencyKey,
            String requestPayloadJson,
            String payloadHash
    ) {
        String normalizedKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? null
                : idempotencyKey.strip();

        if (normalizedKey != null) {
            Optional<AiAgentRun> existing = runRepository
                    .findByCompanyIdAndIdempotencyKey(companyId, normalizedKey);
            if (existing.isPresent()) {
                verifyMatchingPayloadHash(existing.get(), normalizedKey, payloadHash);
                return new RunCreationOutcome(existing.get(), true);
            }
        }

        try {
            AiAgentRun created = transactionTemplate.execute(tx -> {
                AiAgentRun entity = new AiAgentRun(
                        companyId, userId, conversationId, normalizedKey, requestPayloadJson);
                bindTraceIdIfMissing(entity);
                return runRepository.saveAndFlush(entity);
            });
            if (created == null) {
                throw new IllegalStateException("Failed to persist new agent run");
            }
            return new RunCreationOutcome(created, false);
        } catch (DataIntegrityViolationException ex) {
            if (normalizedKey == null) {
                throw ex;
            }
            AiAgentRun raced = runRepository.findByCompanyIdAndIdempotencyKey(companyId, normalizedKey)
                    .orElseThrow(() -> ex);
            verifyMatchingPayloadHash(raced, normalizedKey, payloadHash);
            return new RunCreationOutcome(raced, true);
        }
    }

    /**
     * Persists a short-lived {@link AiAgentRun} in {@link AgentRunState#EXECUTING} state to
     * anchor a standalone CRM tool execution (outside {@code AgentOrchestrator}) against the
     * {@code ai_tool_executions.run_id} foreign key.
     */
    public UUID startStandaloneToolRun(
            long companyId,
            long userId,
            String toolName,
            String sanitizedRequestJson
    ) {
        String requestPayload = buildStandalonePayload(toolName, sanitizedRequestJson);
        AiAgentRun created = transactionTemplate.execute(tx -> {
            AiAgentRun entity = new AiAgentRun(companyId, userId, null, null, requestPayload);
            entity.setState(AgentRunState.EXECUTING);
            entity.setIntent(truncate(toolName, 100));
            entity.incrementToolCallCount();
            bindTraceIdIfMissing(entity);
            return runRepository.saveAndFlush(entity);
        });
        if (created == null) {
            throw new IllegalStateException("Failed to create standalone agent run for tool: " + toolName);
        }
        return created.getId();
    }

    /**
     * Transitions a standalone tool anchor run from {@link AgentRunState#EXECUTING} to
     * {@link AgentRunState#COMPLETED} or {@link AgentRunState#FAILED} with optimistic locking.
     */
    public void finishStandaloneToolRun(
            UUID runId,
            long companyId,
            boolean succeeded,
            String responsePayloadJson,
            String errorMessage
    ) {
        try {
            transactionTemplate.executeWithoutResult(tx ->
                    runRepository.findByIdAndCompanyId(runId, companyId).ifPresent(run -> {
                        if (run.getState().isTerminal()) {
                            return;
                        }
                        run.setState(succeeded ? AgentRunState.COMPLETED : AgentRunState.FAILED);
                        if (responsePayloadJson != null) {
                            run.setResponsePayload(responsePayloadJson);
                        }
                        if (errorMessage != null) {
                            run.setErrorMessage(errorMessage);
                        }
                        run.setCompletedAt(Instant.now());
                        runRepository.saveAndFlush(run);
                    })
            );
        } catch (ObjectOptimisticLockingFailureException ex) {
            throw new ConcurrentCoordinationException(
                    "Concurrent state modification conflict on standalone run " + runId, ex);
        }
    }

    /**
     * Records a standalone tool anchor run directly in {@link AgentRunState#FAILED} state in a
     * single insert when pre-execution guards block the call before CRM invocation.
     */
    public UUID recordTerminalStandaloneToolRun(
            long companyId,
            long userId,
            String toolName,
            String sanitizedRequestJson,
            String errorMessage
    ) {
        String requestPayload = buildStandalonePayload(toolName, sanitizedRequestJson);
        AiAgentRun created = transactionTemplate.execute(tx -> {
            AiAgentRun entity = new AiAgentRun(companyId, userId, null, null, requestPayload);
            entity.setState(AgentRunState.FAILED);
            entity.setIntent(truncate(toolName, 100));
            entity.setErrorMessage(errorMessage);
            entity.incrementToolCallCount();
            entity.setCompletedAt(Instant.now());
            bindTraceIdIfMissing(entity);
            return runRepository.saveAndFlush(entity);
        });
        if (created == null) {
            throw new IllegalStateException("Failed to record terminal standalone run for tool: " + toolName);
        }
        return created.getId();
    }

    public boolean isStandaloneToolRunPayload(String requestPayload) {
        if (requestPayload == null || requestPayload.isBlank()) {
            return false;
        }
        try {
            return jsonMapper.readTree(requestPayload).path("standaloneTool").asBoolean(false);
        } catch (Exception ex) {
            return false;
        }
    }

    public AiAgentRun transition(
            UUID runId,
            long companyId,
            AgentRunState targetState,
            String intent,
            AgentVerificationStatus verificationStatus,
            String responsePayloadJson,
            String errorMessage
    ) {
        return transitionInternal(
                runId, companyId, null, targetState, intent, verificationStatus, responsePayloadJson, errorMessage);
    }

    public AiAgentRun transitionExpected(
            UUID runId,
            long companyId,
            AgentRunState expectedState,
            AgentRunState targetState,
            String intent,
            AgentVerificationStatus verificationStatus,
            String responsePayloadJson,
            String errorMessage
    ) {
        return transitionInternal(
                runId,
                companyId,
                expectedState,
                targetState,
                intent,
                verificationStatus,
                responsePayloadJson,
                errorMessage);
    }

    private AiAgentRun transitionInternal(
            UUID runId,
            long companyId,
            AgentRunState expectedState,
            AgentRunState targetState,
            String intent,
            AgentVerificationStatus verificationStatus,
            String responsePayloadJson,
            String errorMessage
    ) {
        try {
            return transactionTemplate.execute(tx -> {
                AiAgentRun run = runRepository.findByIdAndCompanyId(runId, companyId)
                        .orElseThrow(() -> new ResourceNotFoundException("Agent run not found: " + runId));

                AgentRunState current = run.getState();
                if (expectedState != null && current != expectedState) {
                    throw new ConcurrentCoordinationException(
                            "Agent run " + runId + " changed state concurrently (expected "
                                    + expectedState + " but found " + current + ")");
                }
                if (!current.canTransitionTo(targetState)) {
                    throw new InvalidStateTransitionException(
                            "Illegal agent run transition from " + current + " to " + targetState
                                    + " for run " + runId);
                }

                run.setState(targetState);
                bindTraceIdIfMissing(run);
                if (intent != null && !intent.isBlank()) {
                    run.setIntent(intent);
                }
                if (verificationStatus != null) {
                    run.setVerificationStatus(verificationStatus);
                }
                if (responsePayloadJson != null) {
                    run.setResponsePayload(responsePayloadJson);
                }
                if (errorMessage != null) {
                    run.setErrorMessage(errorMessage);
                }
                if (targetState.isTerminal()) {
                    run.setCompletedAt(Instant.now());
                }

                AiAgentRun saved = runRepository.saveAndFlush(run);
                log.atDebug()
                        .addKeyValue("companyId", companyId)
                        .addKeyValue("runId", runId)
                        .addKeyValue("fromState", current)
                        .addKeyValue("toState", targetState)
                        .log("Agent run state transitioned");
                return saved;
            });
        } catch (ObjectOptimisticLockingFailureException ex) {
            throw new ConcurrentCoordinationException(
                    "Concurrent state modification conflict on agent run " + runId, ex);
        }
    }

    public void markFailedSafely(UUID runId, long companyId, String errorMessage) {
        transactionTemplate.executeWithoutResult(tx ->
                runRepository.findByIdAndCompanyId(runId, companyId).ifPresent(run -> {
                    if (!run.getState().isTerminal()) {
                        run.setState(AgentRunState.FAILED);
                        run.setErrorMessage(errorMessage);
                        run.setCompletedAt(Instant.now());
                        runRepository.save(run);
                    }
                })
        );
    }

    public void incrementIteration(UUID runId, long companyId) {
        transactionTemplate.executeWithoutResult(tx ->
                runRepository.findByIdAndCompanyId(runId, companyId).ifPresent(run -> {
                    run.incrementIterationCount();
                    runRepository.save(run);
                })
        );
    }

    public void incrementToolCallCount(UUID runId, long companyId) {
        transactionTemplate.executeWithoutResult(tx ->
                runRepository.findByIdAndCompanyId(runId, companyId).ifPresent(run -> {
                    run.incrementToolCallCount();
                    runRepository.save(run);
                })
        );
    }

    public AiAgentRun attachConversation(UUID runId, long companyId, UUID conversationId) {
        return transactionTemplate.execute(tx -> {
            AiAgentRun run = runRepository.findByIdAndCompanyId(runId, companyId)
                    .orElseThrow(() -> new ResourceNotFoundException("Agent run not found: " + runId));
            run.setConversationId(conversationId);
            return runRepository.saveAndFlush(run);
        });
    }

    @Transactional(readOnly = true)
    public AiAgentRun getRunForCompany(UUID runId, long companyId) {
        return runRepository.findByIdAndCompanyId(runId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent run not found: " + runId));
    }

    private void verifyMatchingPayloadHash(
            AiAgentRun existing,
            String idempotencyKey,
            String incomingPayloadHash
    ) {
        String existingHash = extractPayloadHash(existing.getRequestPayload());
        if (existingHash != null && incomingPayloadHash != null && !existingHash.equals(incomingPayloadHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key '" + idempotencyKey
                            + "' was already used for a different request payload");
        }
    }

    private String extractPayloadHash(String requestPayload) {
        if (requestPayload == null || requestPayload.isBlank()) {
            return null;
        }
        try {
            JsonNode node = jsonMapper.readTree(requestPayload);
            JsonNode hashNode = node.get("payloadHash");
            return (hashNode != null && !hashNode.isNull()) ? hashNode.asString() : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private void bindTraceIdIfMissing(AiAgentRun run) {
        if (run.getTraceId() != null) {
            return;
        }
        String traceId = CorrelationContextHolder.currentTraceIdOrNull();
        if (traceId != null && !traceId.isBlank()) {
            run.setTraceId(truncate(traceId, 64));
        }
    }

    private String buildStandalonePayload(String toolName, String sanitizedRequestJson) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("standaloneTool", true);
        node.put("toolName", toolName == null ? "" : toolName);
        if (sanitizedRequestJson == null || sanitizedRequestJson.isBlank()) {
            node.putNull("args");
        } else {
            try {
                node.set("args", jsonMapper.readTree(sanitizedRequestJson));
            } catch (Exception ex) {
                node.put("args", sanitizedRequestJson);
            }
        }
        try {
            return jsonMapper.writeValueAsString(node);
        } catch (Exception ex) {
            return "{\"standaloneTool\":true}";
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
