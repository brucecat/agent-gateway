package io.agentgateway.consumer.ingest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.metrics.ConsumerMetrics;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.AnalyticsStoreException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Single ingestion path shared by the HTTP controller and the Kafka listeners.
 * Validates, stores idempotently, and records counters; storage failures are
 * counted and rethrown so HTTP returns 503 and Kafka can retry.
 */
@Service
public class EventIngestionService {

    private final AnalyticsStore store;
    private final EventValidator validator;
    private final ConsumerMetrics metrics;
    private final ObjectMapper objectMapper;

    public EventIngestionService(AnalyticsStore store, EventValidator validator, ConsumerMetrics metrics,
                                 ObjectMapper objectMapper) {
        this.store = store;
        this.validator = validator;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    /** HTTP ingest entry point for a deserialized usage event. */
    public void ingestUsage(UsageEvent event) {
        List<String> errors = validator.validate(event);
        if (!errors.isEmpty()) {
            metrics.recordIngestFailure();
            throw new EventValidationException("Invalid usage event: " + String.join("; ", errors));
        }
        boolean newlyStored;
        try {
            newlyStored = store.saveUsage(event);
        } catch (AnalyticsStoreException failure) {
            metrics.recordStoreFailure();
            throw failure;
        }
        metrics.recordUsageAccepted(event, newlyStored);
    }

    /** HTTP ingest entry point for a deserialized audit event. */
    public void ingestAudit(AuditEvent event) {
        List<String> errors = validator.validate(event);
        if (!errors.isEmpty()) {
            metrics.recordIngestFailure();
            throw new EventValidationException("Invalid audit event: " + String.join("; ", errors));
        }
        boolean newlyStored;
        try {
            newlyStored = store.saveAudit(event);
        } catch (AnalyticsStoreException failure) {
            metrics.recordStoreFailure();
            throw failure;
        }
        metrics.recordAuditAccepted(event, newlyStored);
    }

    /** Kafka entry point: message value is the event as a JSON string. */
    public void ingestUsagePayload(String payload) {
        ingestUsage(parsePayload(payload, UsageEvent.class, "usage"));
    }

    /** Kafka entry point: message value is the event as a JSON string. */
    public void ingestAuditPayload(String payload) {
        ingestAudit(parsePayload(payload, AuditEvent.class, "audit"));
    }

    private <T> T parsePayload(String payload, Class<T> type, String kind) {
        if (payload == null || payload.isBlank()) {
            metrics.recordIngestFailure();
            throw new EventValidationException("Empty " + kind + " event payload");
        }
        T event;
        try {
            event = objectMapper.readValue(payload, type);
        } catch (JsonProcessingException malformed) {
            metrics.recordIngestFailure();
            throw new EventValidationException("Malformed " + kind + " event JSON: " + malformed.getOriginalMessage(),
                    malformed);
        }
        if (event == null) {
            metrics.recordIngestFailure();
            throw new EventValidationException("Empty " + kind + " event payload");
        }
        return event;
    }
}
