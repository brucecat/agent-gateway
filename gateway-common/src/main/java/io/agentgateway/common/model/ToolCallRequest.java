package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ToolCallRequest(
        @NotBlank @Size(max = 100) String agentId,
        @NotBlank @Size(max = 100) String toolName,
        @NotNull Map<String, Object> arguments
) {
}
