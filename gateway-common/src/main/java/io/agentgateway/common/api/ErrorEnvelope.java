package io.agentgateway.common.api;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ErrorEnvelope(ErrorDetail error) {

    public static ErrorEnvelope of(String code, String message, String traceId) {
        return new ErrorEnvelope(new ErrorDetail(code, message, traceId, null, Map.of()));
    }

    public static ErrorEnvelope of(String code, String message, String traceId, Integer retryAfterSeconds) {
        return new ErrorEnvelope(new ErrorDetail(code, message, traceId, retryAfterSeconds, Map.of()));
    }

    public static ErrorEnvelope of(String code, String message, String traceId, Map<String, Object> details) {
        return new ErrorEnvelope(new ErrorDetail(code, message, traceId, null, details));
    }
}
