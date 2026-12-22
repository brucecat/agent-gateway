package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * A route to an Agent orchestrator. tenant_id == null is a global default route;
 * a tenant-specific route takes precedence over global routes for that tenant.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AgentRouteConfig(
        long id,
        String tenantId,
        String agentId,
        String upstreamUrl,
        String streamUrl,
        String fallbackUrl,
        String fallbackStreamUrl,
        String wsUrl,
        String fallbackWsUrl,
        int weight,
        boolean enabled
) {
}
