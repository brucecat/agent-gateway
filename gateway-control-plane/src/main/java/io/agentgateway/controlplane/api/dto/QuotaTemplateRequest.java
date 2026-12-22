package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QuotaTemplateRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 500) String description,
        @Min(0) int qpsLimit,
        @Min(0) long dailyRequestLimit,
        @Min(0) long dailyTokenLimit,
        @Min(0) int maxSseConnections
) {
}
