package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PermissionUpdateRequest(
        List<String> allowedAgents,
        List<String> allowedTools,
        List<String> allowedModels,
        Map<String, List<String>> agentAllowedTools
) {
}
