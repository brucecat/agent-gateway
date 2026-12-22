package io.agentgateway.consumer.ingest;

/**
 * The request/event payload is structurally invalid (missing required fields,
 * negative counters, malformed JSON from Kafka, ...). Maps to HTTP 400.
 */
public class EventValidationException extends RuntimeException {

    public EventValidationException(String message) {
        super(message);
    }

    public EventValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
