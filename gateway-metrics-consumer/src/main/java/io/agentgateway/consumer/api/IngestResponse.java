package io.agentgateway.consumer.api;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * 202 response for the internal ingest endpoints:
 * {@code {"accepted":true,"event_id":"..."}}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record IngestResponse(boolean accepted, String eventId) {
}
