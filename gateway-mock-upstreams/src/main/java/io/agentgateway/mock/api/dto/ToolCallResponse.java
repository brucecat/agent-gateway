package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ToolCallResponse(
        String toolName,
        String tenantId,
        String agentId,
        Map<String, Object> result,
        String traceId
) {
}
