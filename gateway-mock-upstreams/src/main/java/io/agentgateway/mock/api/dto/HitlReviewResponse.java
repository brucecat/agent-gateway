package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record HitlReviewResponse(
        String status,
        String reviewId,
        String toolName,
        String tenantId,
        String traceId
) {
}
