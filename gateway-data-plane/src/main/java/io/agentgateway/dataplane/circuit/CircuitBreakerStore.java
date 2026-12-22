package io.agentgateway.dataplane.circuit;

import reactor.core.publisher.Mono;

public interface CircuitBreakerStore {

    Mono<CircuitDecision> beforeCall(String key, CircuitSettings settings);

    /**
     * @return the new state code: 0 CLOSED, 1 OPEN, 2 HALF_OPEN.
     */
    Mono<Integer> record(String key, CircuitSettings settings, boolean success);
}
