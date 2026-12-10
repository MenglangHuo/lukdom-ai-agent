package com.bronx.ai.common.exception;

/**
 * Thrown when concurrent requests/workers contend on an agent run, idempotency key,
 * approval decision, or CRM write resource lock, or fail optimistic state fencing.
 */
public class ConcurrentCoordinationException extends RuntimeException {

    public ConcurrentCoordinationException(String message) {
        super(message);
    }

    public ConcurrentCoordinationException(String message, Throwable cause) {
        super(message, cause);
    }
}
