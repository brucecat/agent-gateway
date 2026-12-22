package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AgentRunResponse(
        String agentId,
        String tenantId,
        String traceId,
        String model,
        String answer,
        TokenUsage usage,
        List<ToolCall> toolCalls,
        boolean degraded
) {
}
