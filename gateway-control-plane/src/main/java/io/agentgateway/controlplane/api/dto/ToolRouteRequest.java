package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.agentgateway.common.model.RiskLevel;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ToolRouteRequest(
        @NotBlank @Size(max = 100) String toolName,
        @NotBlank @Size(max = 1000) String upstreamUrl,
        @NotNull RiskLevel riskLevel,
        Boolean enabled
) {
}
