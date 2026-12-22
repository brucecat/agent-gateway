package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CreateTenantRequest(
        @NotBlank @Size(max = 64) String tenantId,
        @NotBlank @Size(max = 200) String tenantName,
        @Email @Size(max = 255) String contactEmail,
        @NotBlank @Size(max = 100) String quotaTemplateName,
        List<String> allowedAgents,
        List<String> allowedTools,
        List<String> allowedModels,
        Map<String, List<String>> agentAllowedTools
) {
}
