package io.agentgateway.dataplane.auth;

import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantConfig;

import java.time.Instant;
import java.util.Set;

public record AuthContext(
        String tenantId,
        String tenantName,
        Long keyId,
        String keyName,
        String keyPrefix,
        TenantConfig tenant,
        Set<String> scopedAgents,
        Set<String> scopedTools,
        Set<String> scopedModels,
        Instant expiresAt,
        String clientIp,
        int globalQpsLimit,
        Instant authenticatedAt
) {

    public PolicyConfig policy() {
        return tenant.policy();
    }
}
