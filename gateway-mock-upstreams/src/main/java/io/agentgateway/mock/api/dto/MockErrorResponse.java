package io.agentgateway.mock.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MockErrorResponse(
        MockErrorDetail error
) {

    public static MockErrorResponse of(String code, String message, String traceId) {
        return new MockErrorResponse(new MockErrorDetail(code, message, traceId, null, Map.of()));
    }
}
