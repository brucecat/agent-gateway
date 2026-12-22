package io.agentgateway.dataplane.proxy;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.support.GatewayException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Attempts weighted primary targets and then configured fallback targets. A
 * circuit-open target is skipped; a 5xx/429/timeout/connect failure advances to
 * the next target. 2xx and 4xx responses stop the retry loop because the
 * downstream made a decision. Route circuit outcomes are recorded per target.
 */
@Component
@RequiredArgsConstructor
public class ProxyExecutor {

    private final CircuitBreakerService circuitBreakerService;

    public Mono<ProxyExecution> execute(List<ProxyTarget> targets, AuthContext auth, String scope,
                                        Function<ProxyTarget, Mono<UpstreamResponse>> sender) {
        AttemptState state = new AttemptState();
        return attempt(targets, 0, auth, scope, sender, state)
                .map(result -> result != null ? result : state.failure(targets));
    }

    private Mono<ProxyExecution> attempt(List<ProxyTarget> targets, int index, AuthContext auth, String scope,
                                         Function<ProxyTarget, Mono<UpstreamResponse>> sender, AttemptState state) {
        if (index >= targets.size()) {
            return Mono.just(state.failure(targets));
        }
        ProxyTarget target = targets.get(index);
        state.lastTarget = target;
        state.attempts = index + 1;
        return circuitBreakerService.before(auth, target.circuitKey(), scope)
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        state.circuitRetryAfterMs = state.circuitRetryAfterMs == 0 ? decision.retryAfterMs()
                                : Math.min(state.circuitRetryAfterMs, decision.retryAfterMs());
                        state.anyCircuitOpen = true;
                        return attempt(targets, index + 1, auth, scope, sender, state);
                    }
                    return sender.apply(target)
                            .flatMap(response -> {
                                int status = response.status();
                                if (status >= 500 || status == 429) {
                                    state.lastError = new GatewayException(HttpStatus.BAD_GATEWAY,
                                            GatewayErrorCodes.UPSTREAM_ERROR,
                                            "Upstream returned HTTP " + status);
                                    return circuitBreakerService.record(auth, target.circuitKey(), false)
                                            .then(attempt(targets, index + 1, auth, scope, sender, state));
                                }
                                return circuitBreakerService.record(auth, target.circuitKey(), true)
                                        .thenReturn(new ProxyExecution(target, response, null, target.fallback(),
                                                state.attempts));
                            })
                            .onErrorResume(error -> {
                                GatewayException mapped = mapError(error);
                                state.lastError = mapped;
                                return circuitBreakerService.record(auth, target.circuitKey(), false)
                                        .then(attempt(targets, index + 1, auth, scope, sender, state));
                            });
                });
    }

    private static GatewayException mapError(Throwable error) {
        if (error instanceof UpstreamTimeoutException || error instanceof TimeoutException) {
            return new GatewayException(HttpStatus.GATEWAY_TIMEOUT, GatewayErrorCodes.UPSTREAM_TIMEOUT,
                    "Upstream timed out");
        }
        if (error instanceof WebClientRequestException || error instanceof ConnectException) {
            return new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "Could not connect to upstream");
        }
        if (error instanceof GatewayException gatewayException) {
            return gatewayException;
        }
        return new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                "Upstream request failed");
    }

    private static final class AttemptState {
        private GatewayException lastError;
        private boolean anyCircuitOpen;
        private long circuitRetryAfterMs;
        private ProxyTarget lastTarget;
        private int attempts;

        private ProxyExecution failure(List<ProxyTarget> targets) {
            ProxyTarget target = lastTarget != null ? lastTarget
                    : (targets == null || targets.isEmpty() ? null : targets.get(0));
            if (lastError != null) {
                return new ProxyExecution(target, null, lastError, target != null && target.fallback(), attempts);
            }
            if (anyCircuitOpen) {
                int retryAfter = (int) Math.max(1, (circuitRetryAfterMs + 999) / 1000);
                return new ProxyExecution(target, null, new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                        GatewayErrorCodes.CIRCUIT_OPEN, "All upstream routes are circuit-open", retryAfter),
                        target != null && target.fallback(), attempts);
            }
            return new ProxyExecution(target, null, new GatewayException(HttpStatus.BAD_GATEWAY,
                    GatewayErrorCodes.UPSTREAM_ERROR, "No upstream target was available"), false, attempts);
        }
    }
}
