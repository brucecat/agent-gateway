package io.agentgateway.consumer.ingest;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Field level validation for ingested events. Only invariants needed for
 * storage and query correctness are enforced; unknown/newer JSON fields and
 * optional event fields are tolerated so the producer can evolve.
 */
@Component
public class EventValidator {

    private static final int MAX_EVENT_ID_LENGTH = 512;
    private static final int MAX_TENANT_ID_LENGTH = 255;

    public List<String> validate(UsageEvent event) {
        List<String> errors = new ArrayList<>();
        if (event == null) {
            errors.add("event body is required");
            return errors;
        }
        validateIdentity(event.eventId(), event.tenantId(), event.occurredAt(), errors);
        if (event.status() < 0) {
            errors.add("status must not be negative");
        }
        if (event.inputTokens() < 0) {
            errors.add("input_tokens must not be negative");
        }
        if (event.outputTokens() < 0) {
            errors.add("output_tokens must not be negative");
        }
        if (event.totalTokens() < 0) {
            errors.add("total_tokens must not be negative");
        }
        if (event.toolCalls() < 0) {
            errors.add("tool_calls must not be negative");
        }
        if (event.ttftMs() != null && event.ttftMs() < 0) {
            errors.add("ttft_ms must not be negative");
        }
        if (event.durationMs() < 0) {
            errors.add("duration_ms must not be negative");
        }
        return errors;
    }

    public List<String> validate(AuditEvent event) {
        List<String> errors = new ArrayList<>();
        if (event == null) {
            errors.add("event body is required");
            return errors;
        }
        validateIdentity(event.eventId(), event.tenantId(), event.occurredAt(), errors);
        if (isBlank(event.action())) {
            errors.add("action is required");
        }
        return errors;
    }

    private static void validateIdentity(String eventId, String tenantId, Instant occurredAt, List<String> errors) {
        if (isBlank(eventId)) {
            errors.add("event_id is required");
        } else if (eventId.length() > MAX_EVENT_ID_LENGTH) {
            errors.add("event_id must be at most " + MAX_EVENT_ID_LENGTH + " characters");
        }
        if (isBlank(tenantId)) {
            errors.add("tenant_id is required");
        } else if (tenantId.length() > MAX_TENANT_ID_LENGTH) {
            errors.add("tenant_id must be at most " + MAX_TENANT_ID_LENGTH + " characters");
        }
        if (occurredAt == null) {
            errors.add("occurred_at is required");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
