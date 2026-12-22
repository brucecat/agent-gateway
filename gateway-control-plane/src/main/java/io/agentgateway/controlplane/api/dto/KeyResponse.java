package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.agentgateway.common.model.KeyStatus;

import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KeyResponse(
        Long id,
        String tenantId,
        String name,
        String keyPrefix,
        KeyStatus status,
        Instant expiresAt,
        List<String> ipWhitelist,
        List<String> allowedAgents,
        List<String> allowedTools,
        List<String> allowedModels,
        Instant createdAt,
        Instant lastUsedAt,
        Instant revokedAt,
        Long rotatedFromId
) {
}
