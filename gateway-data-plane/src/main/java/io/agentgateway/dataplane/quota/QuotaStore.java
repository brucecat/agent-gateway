package io.agentgateway.dataplane.quota;

import reactor.core.publisher.Mono;

public interface QuotaStore {

    Mono<RateLimitDecision> consumeQps(String key, int limit);

    Mono<DailyDecision> consumeDaily(String key, long limit);

    Mono<Void> decrementDaily(String key);

    Mono<ConnectionDecision> acquireConnection(String key, String connectionId, int limit, long staleBeforeMillis);

    Mono<Void> releaseConnection(String key, String connectionId);

    Mono<TokenDecision> reserveTokens(String key, long limit, long amount, String requestId);

    Mono<TokenSettlement> settleTokens(String key, String requestId, long actualTokens);

    Mono<TokenSettlement> releaseTokens(String key, String requestId);

    Mono<UsageCounters> readUsage(String requestKey, String tokenKey, String connectionKey, long staleBeforeMillis);
}
