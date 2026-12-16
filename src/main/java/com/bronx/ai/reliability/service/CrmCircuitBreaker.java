package com.bronx.ai.reliability.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.bronx.ai.reliability.config.ResilienceProperties;

/**
 * Lightweight per-domain circuit breaker protecting Bronx CRM downstream endpoints
 * from cascading retry storms while failing fast when an upstream domain is unhealthy.
 */
@Component
public class CrmCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(CrmCircuitBreaker.class);

    public enum State {
        CLOSED, OPEN, HALF_OPEN
    }

    private final ResilienceProperties properties;
    private final Clock clock;
    private final Map<String, DomainCircuit> circuits = new ConcurrentHashMap<>();

    @Autowired
    public CrmCircuitBreaker(ResilienceProperties properties) {
        this(properties, Clock.systemUTC());
    }

    static CrmCircuitBreaker withClock(ResilienceProperties properties, Clock clock) {
        return new CrmCircuitBreaker(properties, clock);
    }

    private CrmCircuitBreaker(ResilienceProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public boolean allowRequest(String domainKey) {
        DomainCircuit circuit = circuits.computeIfAbsent(domainKey, ignored -> new DomainCircuit());
        return circuit.allowRequest(clock.instant(), properties.circuitOpenDurationSeconds());
    }

    public void recordSuccess(String domainKey) {
        DomainCircuit circuit = circuits.computeIfAbsent(domainKey, ignored -> new DomainCircuit());
        circuit.recordSuccess(domainKey);
    }

    public void recordTransientFailure(String domainKey) {
        DomainCircuit circuit = circuits.computeIfAbsent(domainKey, ignored -> new DomainCircuit());
        circuit.recordFailure(domainKey, clock.instant(), properties.circuitFailureThreshold());
    }

    public State currentState(String domainKey) {
        DomainCircuit circuit = circuits.get(domainKey);
        return circuit == null ? State.CLOSED : circuit.currentState(clock.instant(), properties.circuitOpenDurationSeconds());
    }

    private static final class DomainCircuit {
        private State state = State.CLOSED;
        private int consecutiveFailures = 0;
        private Instant openedAt;
        private boolean halfOpenProbeInFlight = false;

        synchronized boolean allowRequest(Instant now, int openDurationSeconds) {
            if (state == State.CLOSED) {
                return true;
            }
            if (state == State.OPEN) {
                if (openedAt != null && !now.isBefore(openedAt.plusSeconds(openDurationSeconds))) {
                    state = State.HALF_OPEN;
                    halfOpenProbeInFlight = true;
                    return true;
                }
                return false;
            }
            // HALF_OPEN: allow only a single probe at a time
            if (!halfOpenProbeInFlight) {
                halfOpenProbeInFlight = true;
                return true;
            }
            return false;
        }

        synchronized void recordSuccess(String domainKey) {
            if (state != State.CLOSED) {
                log.atInfo().addKeyValue("domain", domainKey).log("CRM circuit breaker closed after probe success");
            }
            state = State.CLOSED;
            consecutiveFailures = 0;
            openedAt = null;
            halfOpenProbeInFlight = false;
        }

        synchronized void recordFailure(String domainKey, Instant now, int threshold) {
            halfOpenProbeInFlight = false;
            if (state == State.HALF_OPEN) {
                state = State.OPEN;
                openedAt = now;
                log.atWarn().addKeyValue("domain", domainKey).log("CRM circuit breaker re-opened after half-open probe failure");
                return;
            }
            consecutiveFailures++;
            if (consecutiveFailures >= threshold && state == State.CLOSED) {
                state = State.OPEN;
                openedAt = now;
                log.atWarn()
                        .addKeyValue("domain", domainKey)
                        .addKeyValue("failures", consecutiveFailures)
                        .log("CRM circuit breaker opened");
            }
        }

        synchronized State currentState(Instant now, int openDurationSeconds) {
            if (state == State.OPEN
                    && openedAt != null
                    && !now.isBefore(openedAt.plusSeconds(openDurationSeconds))) {
                return State.HALF_OPEN;
            }
            return state;
        }
    }
}
