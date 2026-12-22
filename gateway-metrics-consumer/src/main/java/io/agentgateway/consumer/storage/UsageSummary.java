package io.agentgateway.consumer.storage;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Map;

/**
 * Aggregated usage metrics for a tenant and time range. Serialized directly as
 * the {@code /analytics/v1/usage/summary} response.
 *
 * <p>An error request is one with {@code status >= 400} or a non-empty
 * {@code error_code}. Averages are {@code null} when no request contributed a
 * value (e.g. no events in range, or no {@code ttft_ms}).</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record UsageSummary(
        String tenantId,
        Instant from,
        Instant to,
        long requests,
        long successRequests,
        long errorRequests,
        long inputTokens,
        long outputTokens,
        long totalTokens,
        long toolCalls,
        Double avgDurationMs,
        Double avgTtftMs,
        Map<Integer, Long> byStatus
) {
}
