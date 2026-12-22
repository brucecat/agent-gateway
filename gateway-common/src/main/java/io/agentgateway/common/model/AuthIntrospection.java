package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.List;

/**
 * Result of validating an access key in the control plane. The data plane caches
 * authenticated results for a short period; invalid or expired keys are not cached.
 *
 * <p>Empty scope/ip lists mean "no restriction" so that a key without scopes
 * inherits all of its tenant's permissions.</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AuthIntrospection(
        boolean authenticated,
        String errorCode,
        String errorMessage,
        String tenantId,
        String tenantName,
        TenantStatus tenantStatus,
        Long keyId,
        String keyName,
        String keyPrefix,
        List<String> allowedAgents,
        List<String> allowedTools,
        List<String> allowedModels,
        Instant expiresAt,
        List<String> ipWhitelist,
        Instant serverTime
) {

    public static AuthIntrospection invalid(String code, String message) {
        return new AuthIntrospection(false, code, message, null, null, null, null, null, null,
                List.of(), List.of(), List.of(), null, List.of(), Instant.now());
    }
}
