package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Versioned, self-contained view of the control plane. The data plane can keep
 * serving from its last snapshot if the control plane or Redis goes down.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GatewaySnapshot(
        long version,
        Instant publishedAt,
        PolicyConfig globalPolicy,
        List<TenantConfig> tenants,
        List<AgentRouteConfig> agentRoutes,
        List<ModelRouteConfig> modelRoutes,
        List<ToolRouteConfig> toolRoutes
) {

    public Optional<TenantConfig> tenant(String tenantId) {
        if (tenants == null) {
            return Optional.empty();
        }
        return tenants.stream().filter(t -> t.tenantId().equals(tenantId)).findFirst();
    }

    public Optional<PolicyConfig> optionalGlobalPolicy() {
        return Optional.ofNullable(globalPolicy);
    }
}
