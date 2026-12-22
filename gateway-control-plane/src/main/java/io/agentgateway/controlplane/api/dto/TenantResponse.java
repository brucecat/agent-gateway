package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.fasterxml.jackson.databind.JsonNode;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TenantResponse(
        Long id,
        String tenantId,
        String tenantName,
        TenantStatus status,
        String contactEmail,
        String quotaTemplateName,
        List<String> allowedAgents,
        List<String> allowedTools,
        List<String> allowedModels,
        Map<String, List<String>> agentAllowedTools,
        JsonNode policyOverride,
        PolicyConfig effectivePolicy,
        Instant createdAt,
        Instant updatedAt
) {
}
