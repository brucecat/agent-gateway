package io.agentgateway.dataplane.quota;

import java.time.Instant;

public record QuotaInfo(
        String tenantId,
        String date,
        int qpsLimit,
        int globalQpsLimit,
        long dailyRequestLimit,
        long dailyRequestUsed,
        long dailyRequestRemaining,
        long dailyTokenLimit,
        long dailyTokenUsed,
        long dailyTokenReserved,
        long dailyTokenRemaining,
        int maxSseConnections,
        int activeSseConnections,
        Instant serverTime
) {
}
