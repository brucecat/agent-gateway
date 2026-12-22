package io.agentgateway.dataplane.circuit;

import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Circuit breakers are scoped per tenant so one tenant's failing Key/route
 * cannot open a breaker for another tenant. Targets are agent/model/tool route
 * keys; the tenant breaker covers the aggregate request path.
 */
@Service
@RequiredArgsConstructor
public class CircuitBreakerService {

    private final CircuitBreakerStore store;
    private final GatewayMetrics metrics;

    public Mono<CircuitDecision> before(AuthContext auth, String logicalKey, String scope) {
        PolicyConfig policy = auth.policy();
        CircuitSettings settings = CircuitSettings.from(policy);
        if (!settings.enabled()) {
            return Mono.just(CircuitDecision.allowed("CLOSED"));
        }
        return store.beforeCall(scopedKey(auth, logicalKey), settings)
                .doOnNext(decision -> {
                    if (!decision.allowed()) {
                        metrics.recordCircuitOpen(auth.tenantId(), scope);
                    }
                });
    }

    public Mono<Void> record(AuthContext auth, String logicalKey, boolean success) {
        CircuitSettings settings = CircuitSettings.from(auth.policy());
        if (!settings.enabled()) {
            return Mono.empty();
        }
        return store.record(scopedKey(auth, logicalKey), settings, success).then();
    }

    public Mono<CircuitDecision> beforeTenant(AuthContext auth) {
        return before(auth, "tenant", "tenant");
    }

    public Mono<Void> recordTenant(AuthContext auth, boolean success) {
        return record(auth, "tenant", success);
    }

    private static String scopedKey(AuthContext auth, String logicalKey) {
        return "t:" + auth.tenantId() + ":" + logicalKey;
    }
}
