package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AgentRouteRequest(
        @Size(max = 64) String tenantId,
        @NotBlank @Size(max = 100) String agentId,
        @NotBlank @Size(max = 1000) String upstreamUrl,
        @Size(max = 1000) String streamUrl,
        @Size(max = 1000) String fallbackUrl,
        @Size(max = 1000) String fallbackStreamUrl,
        @Size(max = 1000) String wsUrl,
        @Size(max = 1000) String fallbackWsUrl,
        @Min(1) int weight,
        Boolean enabled
) {
}
