package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ToolRouteConfig(
        long id,
        String toolName,
        String upstreamUrl,
        RiskLevel riskLevel,
        boolean enabled
) {
}
