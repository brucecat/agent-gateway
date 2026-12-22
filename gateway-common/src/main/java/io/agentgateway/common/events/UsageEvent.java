package io.agentgateway.common.events;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;

/**
 * Async call record emitted for every authenticated gateway request. The hot path
 * never writes this synchronously to a database: it goes to Kafka (or the HTTP
 * ingest fallback) and is spooled locally if both transports are unavailable.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record UsageEvent(
        String eventId,
        Instant occurredAt,
        String tenantId,
        String keyId,
        String agentId,
        String model,
        String route,
        String method,
        String path,
        int status,
        boolean stream,
        long inputTokens,
        long outputTokens,
        long totalTokens,
        int toolCalls,
        Long ttftMs,
        long durationMs,
        String traceId,
        String errorCode,
        boolean degraded,
        boolean hitl
) {
}
