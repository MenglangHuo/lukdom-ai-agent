package com.bronx.ai.agent.service;

import com.bronx.ai.agent.dto.AgentRunEventDto;
import com.bronx.ai.agent.enums.AgentRunState;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Tenant-scoped in-memory SSE broker broadcasting live agent run progress events keyed by
 * {@code (companyId, runId)}, plus thread-scoped direct stream listener support.
 */
@Component
public class AgentRunStreamBroker {

    private static final Logger log = LoggerFactory.getLogger(AgentRunStreamBroker.class);
    private static final ThreadLocal<Consumer<AgentRunEventDto>> ACTIVE_EVENT_LISTENER =
            new ThreadLocal<>();

    private record StreamKey(long companyId, UUID runId) {}

    private final Map<StreamKey, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();

    public SseEmitter register(long companyId, UUID runId, long timeoutMs) {
        StreamKey key = new StreamKey(companyId, runId);
        SseEmitter emitter = new SseEmitter(timeoutMs);
        List<SseEmitter> list = subscribers.computeIfAbsent(key, ignored -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        Runnable cleanup = () -> removeEmitter(key, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }

    public void publish(AgentRunEventDto event) {
        if (event == null || event.runId() == null) {
            return;
        }
        StreamKey key = new StreamKey(event.companyId(), event.runId());
        List<SseEmitter> emitters = subscribers.get(key);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        boolean terminal = isTerminalEvent(event.eventType());
        for (SseEmitter emitter : emitters) {
            sendSafely(emitter, event, terminal, () -> removeEmitter(key, emitter));
        }
        if (terminal) {
            subscribers.remove(key);
        }
    }

    /**
     * Emits a progress event both to the current virtual thread's direct SSE listener (if bound)
     * and to any registered {@code GET /events} subscribers for the same {@code (companyId, runId)}.
     */
    public void emitProgress(
            UUID runId,
            long companyId,
            String eventType,
            AgentRunState state,
            String stepType,
            String message,
            UUID pendingApprovalId
    ) {
        AgentRunEventDto event = new AgentRunEventDto(
                runId,
                companyId,
                eventType,
                state,
                stepType,
                message,
                pendingApprovalId,
                null,
                Instant.now());
        Consumer<AgentRunEventDto> activeListener = ACTIVE_EVENT_LISTENER.get();
        if (activeListener != null) {
            try {
                activeListener.accept(event);
            } catch (Exception ignored) {
                // Keep orchestration resilient if client listener fails
            }
        }
        publish(event);
    }

    /**
     * Binds a thread-scoped direct SSE listener for the duration of a streamed run and returns
     * the previously bound listener (if any) so callers can restore it in a {@code finally} block.
     */
    public Consumer<AgentRunEventDto> bindActiveListener(Consumer<AgentRunEventDto> listener) {
        Consumer<AgentRunEventDto> previous = ACTIVE_EVENT_LISTENER.get();
        if (listener != null) {
            ACTIVE_EVENT_LISTENER.set(listener);
        }
        return previous;
    }

    public void restoreActiveListener(Consumer<AgentRunEventDto> previous) {
        if (previous != null) {
            ACTIVE_EVENT_LISTENER.set(previous);
        } else {
            ACTIVE_EVENT_LISTENER.remove();
        }
    }

    public static void sendToEmitter(SseEmitter emitter, AgentRunEventDto event) {
        if (emitter == null || event == null) {
            return;
        }
        boolean terminal = isTerminalEvent(event.eventType());
        sendSafely(emitter, event, terminal, null);
    }

    private static void sendSafely(
            SseEmitter emitter, AgentRunEventDto event, boolean terminal, Runnable cleanup) {
        try {
            emitter.send(
                    SseEmitter.event()
                            .name(event.eventType())
                            .data(event, MediaType.APPLICATION_JSON));
            if (terminal) {
                emitter.complete();
            }
        } catch (IOException | IllegalStateException ex) {
            log.atDebug()
                    .addKeyValue("companyId", event.companyId())
                    .addKeyValue("runId", event.runId())
                    .addKeyValue("eventType", event.eventType())
                    .log("Closing disconnected SSE client stream");
            if (cleanup != null) {
                cleanup.run();
            }
            try {
                emitter.completeWithError(ex);
            } catch (Exception ignored) {
                // Emitter already finalized
            }
        }
    }

    private void removeEmitter(StreamKey key, SseEmitter emitter) {
        List<SseEmitter> list = subscribers.get(key);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                subscribers.remove(key, list);
            }
        }
    }

    private static boolean isTerminalEvent(String eventType) {
        return "run.completed".equals(eventType)
                || "run.failed".equals(eventType)
                || "approval.required".equals(eventType);
    }

    public int activeSubscriberCount(long companyId, UUID runId) {
        List<SseEmitter> list = subscribers.get(new StreamKey(companyId, runId));
        return list == null ? 0 : list.size();
    }
}
