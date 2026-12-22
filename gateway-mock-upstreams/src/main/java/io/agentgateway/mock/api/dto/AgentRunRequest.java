package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AgentRunRequest(
        String tenantId,
        String agentId,
        String traceId,
        String input,
        List<MockChatMessage> messages,
        String model,
        String sessionId,
        Integer maxTokens,
        Map<String, Object> metadata
) {
}
