package io.agentgateway.dataplane.quota;

public record QuotaAdmission(
        String tenantId,
        String date,
        String requestId,
        String requestKey,
        String tokenKey,
        String connectionKey,
        String connectionId,
        long reservedTokens,
        boolean dailyRequestCounted
) {
}
