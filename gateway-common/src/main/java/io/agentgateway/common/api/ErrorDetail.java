package io.agentgateway.common.api;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ErrorDetail(
        String code,
        String message,
        String traceId,
        Integer retryAfterSeconds,
        Map<String, Object> details
) {
}
