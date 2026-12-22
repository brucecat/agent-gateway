package io.agentgateway.common.events;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AuditEvent(
        String eventId,
        Instant occurredAt,
        String tenantId,
        String actor,
        String action,
        String resourceType,
        String resourceId,
        String detail,
        String traceId,
        String severity
) {
}
