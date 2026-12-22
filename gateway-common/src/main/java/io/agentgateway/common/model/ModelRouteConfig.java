package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * One weighted provider route for a requested model. All routes with the same
 * model_name form the primary model group; fallback_model names another group.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ModelRouteConfig(
        long id,
        String modelName,
        String upstreamUrl,
        int weight,
        boolean enabled,
        String fallbackModel
) {
}
