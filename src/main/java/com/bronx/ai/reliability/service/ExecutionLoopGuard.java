package com.bronx.ai.reliability.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.bronx.ai.reliability.config.LoopGuardProperties;
import com.bronx.ai.reliability.dto.RunBudgetTracker;
import com.bronx.ai.reliability.enums.LoopStopReason;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.reliability.context.LoopGuardContextHolder;

/**
 * Enforces hard execution bounds on active agent runs: max LLM iterations, max tool calls,
 * canonical SHA-256 duplicate-tool loop detection, token budget caps, and wall-clock deadlines.
 */
@Service
public class ExecutionLoopGuard {

    private static final Logger log = LoggerFactory.getLogger(ExecutionLoopGuard.class);

    private final LoopGuardProperties properties;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    @Autowired
    public ExecutionLoopGuard(LoopGuardProperties properties, JsonMapper jsonMapper) {
        this(properties, jsonMapper, Clock.systemUTC());
    }

    ExecutionLoopGuard(LoopGuardProperties properties, JsonMapper jsonMapper, Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public RunBudgetTracker openTracker(UUID runId, long companyId, int maxIterations) {
        Instant deadline = clock.instant().plusSeconds(properties.maxRunDurationSeconds());
        RunBudgetTracker tracker =
                new RunBudgetTracker(
                        runId,
                        companyId,
                        Math.max(1, maxIterations),
                        properties.maxToolCallsPerRun(),
                        properties.maxDuplicateCalls(),
                        properties.maxTokenBudgetPerRun(),
                        deadline);
        LoopGuardContextHolder.set(tracker);
        return tracker;
    }

    public void beforeLlmTurn() {
        RunBudgetTracker tracker = LoopGuardContextHolder.getOrNull();
        if (tracker == null) {
            return;
        }
        if (tracker.trippedException() != null) {
            throw tracker.trippedException();
        }
        checkDeadline(tracker);
        if (tracker.currentTokens() >= tracker.maxTokenBudget()) {
            throw trip(
                    tracker,
                    LoopStopReason.TOKEN_BUDGET_EXCEEDED,
                    "Stopped safely: token budget of "
                            + tracker.maxTokenBudget()
                            + " tokens reached ("
                            + tracker.currentTokens()
                            + " used)");
        }
        int nextIter = tracker.incrementAndGetIterations();
        if (nextIter > tracker.maxIterations()) {
            throw trip(
                    tracker,
                    LoopStopReason.MAX_ITERATIONS_EXCEEDED,
                    "Stopped safely: exceeded maximum reasoning iterations ("
                            + tracker.maxIterations()
                            + ")");
        }
    }

    public void recordLlmTokens(int tokensAdded) {
        RunBudgetTracker tracker = LoopGuardContextHolder.getOrNull();
        if (tracker == null) {
            return;
        }
        int updated = tracker.addAndGetTokens(tokensAdded);
        if (updated > tracker.maxTokenBudget()) {
            throw trip(
                    tracker,
                    LoopStopReason.TOKEN_BUDGET_EXCEEDED,
                    "Stopped safely: cumulative token usage ("
                            + updated
                            + ") exceeded budget of "
                            + tracker.maxTokenBudget());
        }
    }

    public void beforeToolCall(String toolName, String requestJson) {
        RunBudgetTracker tracker = LoopGuardContextHolder.getOrNull();
        if (tracker == null) {
            return;
        }
        if (tracker.trippedException() != null) {
            throw tracker.trippedException();
        }
        checkDeadline(tracker);

        int nextCalls = tracker.incrementAndGetToolCalls();
        if (nextCalls > tracker.maxToolCalls()) {
            throw trip(
                    tracker,
                    LoopStopReason.MAX_TOOL_CALLS_EXCEEDED,
                    "Stopped safely: exceeded maximum tool calls per run ("
                            + tracker.maxToolCalls()
                            + ") while invoking '"
                            + toolName
                            + "'");
        }

        String signature = computeCanonicalToolSignature(toolName, requestJson);
        int seenCount = tracker.incrementSignatureCount(signature);
        if (seenCount > tracker.maxDuplicateCalls()) {
            throw trip(
                    tracker,
                    LoopStopReason.DUPLICATE_TOOL_LOOP,
                    "Stopped safely: duplicate tool-call loop detected for '"
                            + toolName
                            + "' (repeated "
                            + seenCount
                            + " times; limit="
                            + tracker.maxDuplicateCalls()
                            + ")");
        }
    }

    public String computeCanonicalToolSignature(String toolName, String rawJson) {
        String canonicalJson = canonicalizeJson(rawJson);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash =
                    digest.digest(
                            (toolName + ":" + canonicalJson).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void checkDeadline(RunBudgetTracker tracker) {
        if (clock.instant().isAfter(tracker.deadline())) {
            throw trip(
                    tracker,
                    LoopStopReason.RUN_TIMEOUT_EXCEEDED,
                    "Stopped safely: agent run exceeded maximum execution timeout of "
                            + properties.maxRunDurationSeconds()
                            + "s");
        }
    }

    private LoopGuardException trip(
            RunBudgetTracker tracker, LoopStopReason reason, String message) {
        LoopGuardException ex =
                new LoopGuardException(
                        reason,
                        message,
                        tracker.currentIterations(),
                        tracker.currentToolCalls(),
                        tracker.currentTokens());
        tracker.markTripped(ex);
        log.atWarn()
                .addKeyValue("companyId", tracker.companyId())
                .addKeyValue("runId", tracker.runId())
                .addKeyValue("reason", reason)
                .addKeyValue("iterations", tracker.currentIterations())
                .addKeyValue("toolCalls", tracker.currentToolCalls())
                .addKeyValue("tokens", tracker.currentTokens())
                .log("ExecutionLoopGuard terminated agent run");
        return ex;
    }

    private String canonicalizeJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return "{}";
        }
        try {
            JsonNode tree = jsonMapper.readTree(rawJson);
            JsonNode sorted = sortJsonKeys(tree);
            return jsonMapper.writeValueAsString(sorted);
        } catch (Exception ex) {
            return rawJson.strip();
        }
    }

    private JsonNode sortJsonKeys(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            ObjectNode sorted = jsonMapper.createObjectNode();
            List<String> keys = new ArrayList<>();
            obj.propertyNames().forEach(keys::add);
            Collections.sort(keys);
            for (String key : keys) {
                sorted.set(key, sortJsonKeys(obj.get(key)));
            }
            return sorted;
        }
        if (node instanceof ArrayNode arr) {
            ArrayNode sorted = jsonMapper.createArrayNode();
            for (JsonNode child : arr) {
                sorted.add(sortJsonKeys(child));
            }
            return sorted;
        }
        return node;
    }
}
