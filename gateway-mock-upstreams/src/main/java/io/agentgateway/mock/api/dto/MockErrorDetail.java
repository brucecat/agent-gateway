package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MockErrorDetail(
        String code,
        String message,
        String traceId,
        Integer retryAfterSeconds,
        Map<String, Object> details
) {
}
