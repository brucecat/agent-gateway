package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KeyCreateRequest(
        @NotBlank @Size(max = 120) String name,
        Instant expiresAt,
        List<String> ipWhitelist,
        List<String> allowedAgents,
        List<String> allowedTools,
        List<String> allowedModels
) {
}
