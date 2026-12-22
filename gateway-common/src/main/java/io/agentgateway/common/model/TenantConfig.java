package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;
import java.util.Set;

/**
 * Everything the data plane needs to make a decision for one tenant. The policy
 * here is already merged: global policy -> quota template -> tenant override.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TenantConfig(
        String tenantId,
        String tenantName,
        TenantStatus status,
        String quotaTemplateName,
        PolicyConfig policy,
        Set<String> allowedAgents,
        Set<String> allowedTools,
        Set<String> allowedModels,
        Map<String, Set<String>> agentAllowedTools
) {
}
