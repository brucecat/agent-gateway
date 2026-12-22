package io.agentgateway.dataplane.circuit;

import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Slf4j
@Component
@Primary
@RequiredArgsConstructor
public class ResilientCircuitBreakerStore implements CircuitBreakerStore {

    private final RedisCircuitBreakerStore redisStore;
    private final InMemoryCircuitBreakerStore inMemoryStore;
    private final DataPlaneProperties properties;
    private final GatewayMetrics metrics;

    @Override
    public Mono<CircuitDecision> beforeCall(String key, CircuitSettings settings) {
        if (!properties.isRedisEnabled()) {
            return inMemoryStore.beforeCall(key, settings);
        }
        return redisStore.beforeCall(key, settings).onErrorResume(error -> {
            metrics.recordStoreFallback("circuit");
            log.warn("Circuit store beforeCall failed, using local breaker: {}", error.getMessage());
            return inMemoryStore.beforeCall(key, settings);
        });
    }

    @Override
    public Mono<Integer> record(String key, CircuitSettings settings, boolean success) {
        if (!properties.isRedisEnabled()) {
            return inMemoryStore.record(key, settings, success);
        }
        return redisStore.record(key, settings, success).onErrorResume(error -> {
            metrics.recordStoreFallback("circuit");
            log.warn("Circuit store record failed, using local breaker: {}", error.getMessage());
            return inMemoryStore.record(key, settings, success);
        });
    }
}
