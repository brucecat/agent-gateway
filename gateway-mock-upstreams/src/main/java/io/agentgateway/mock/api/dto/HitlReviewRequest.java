package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record HitlReviewRequest(
        String tenantId,
        String agentId,
        String toolName,
        Map<String, Object> arguments,
        String traceId,
        String riskLevel
) {
}
