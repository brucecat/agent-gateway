package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ModelRouteRequest(
        @NotBlank @Size(max = 100) String modelName,
        @NotBlank @Size(max = 1000) String upstreamUrl,
        @Min(1) int weight,
        Boolean enabled,
        @Size(max = 100) String fallbackModel
) {
}
