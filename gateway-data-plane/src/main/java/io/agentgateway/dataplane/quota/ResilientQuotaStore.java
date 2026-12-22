package io.agentgateway.dataplane.quota;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.config.ConfigManager;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.support.GatewayException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.function.Supplier;

@Slf4j
@Component
@Primary
@RequiredArgsConstructor
public class ResilientQuotaStore implements QuotaStore {

    private final RedisQuotaStore redisQuotaStore;
    private final InMemoryQuotaStore inMemoryQuotaStore;
    private final DataPlaneProperties properties;
    private final ConfigManager configManager;
    private final GatewayMetrics metrics;

    @Override
    public Mono<RateLimitDecision> consumeQps(String key, int limit) {
        return withFallback("consumeQps", () -> redisQuotaStore.consumeQps(key, limit),
                () -> inMemoryQuotaStore.consumeQps(key, limit));
    }

    @Override
    public Mono<DailyDecision> consumeDaily(String key, long limit) {
        return withFallback("consumeDaily", () -> redisQuotaStore.consumeDaily(key, limit),
                () -> inMemoryQuotaStore.consumeDaily(key, limit));
    }

    @Override
    public Mono<Void> decrementDaily(String key) {
        return withFallback("decrementDaily", () -> redisQuotaStore.decrementDaily(key),
                () -> inMemoryQuotaStore.decrementDaily(key));
    }

    @Override
    public Mono<ConnectionDecision> acquireConnection(String key, String connectionId, int limit,
                                                      long staleBeforeMillis) {
        return withFallback("acquireConnection",
                () -> redisQuotaStore.acquireConnection(key, connectionId, limit, staleBeforeMillis),
                () -> inMemoryQuotaStore.acquireConnection(key, connectionId, limit, staleBeforeMillis));
    }

    @Override
    public Mono<Void> releaseConnection(String key, String connectionId) {
        return withFallback("releaseConnection", () -> redisQuotaStore.releaseConnection(key, connectionId),
                () -> inMemoryQuotaStore.releaseConnection(key, connectionId));
    }

    @Override
    public Mono<TokenDecision> reserveTokens(String key, long limit, long amount, String requestId) {
        return withFallback("reserveTokens", () -> redisQuotaStore.reserveTokens(key, limit, amount, requestId),
                () -> inMemoryQuotaStore.reserveTokens(key, limit, amount, requestId));
    }

    @Override
    public Mono<TokenSettlement> settleTokens(String key, String requestId, long actualTokens) {
        return withFallback("settleTokens", () -> redisQuotaStore.settleTokens(key, requestId, actualTokens),
                () -> inMemoryQuotaStore.settleTokens(key, requestId, actualTokens));
    }

    @Override
    public Mono<TokenSettlement> releaseTokens(String key, String requestId) {
        return withFallback("releaseTokens", () -> redisQuotaStore.releaseTokens(key, requestId),
                () -> inMemoryQuotaStore.releaseTokens(key, requestId));
    }

    @Override
    public Mono<UsageCounters> readUsage(String requestKey, String tokenKey, String connectionKey,
                                         long staleBeforeMillis) {
        return withFallback("readUsage",
                () -> redisQuotaStore.readUsage(requestKey, tokenKey, connectionKey, staleBeforeMillis),
                () -> inMemoryQuotaStore.readUsage(requestKey, tokenKey, connectionKey, staleBeforeMillis));
    }

    private <T> Mono<T> withFallback(String operation, Supplier<Mono<T>> primary, Supplier<Mono<T>> fallback) {
        if (!properties.isRedisEnabled()) {
            return fallback.get();
        }
        return primary.get().onErrorResume(error -> {
            metrics.recordStoreFallback("quota");
            if (!failOpenAllowed()) {
                log.error("Quota store failed ({}), fail-open is disabled: {}", operation, error.getMessage());
                return Mono.error(new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                        GatewayErrorCodes.QUOTA_STORE_UNAVAILABLE,
                        "Quota store is unavailable and fail-open is disabled"));
            }
            log.warn("Quota store failed ({}), using per-instance fallback: {}", operation, error.getMessage());
            return fallback.get();
        });
    }

    private boolean failOpenAllowed() {
        return configManager.currentSnapshot()
                .map(snapshot -> snapshot.globalPolicy() == null || snapshot.globalPolicy().isFailOpenOnStoreError())
                .orElse(true);
    }
}
