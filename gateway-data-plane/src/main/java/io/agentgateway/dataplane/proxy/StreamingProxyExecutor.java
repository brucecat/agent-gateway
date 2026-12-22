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
 * The streaming variant of ProxyExecutor. Route-circuit success for a 2xx
 * stream is deferred until the body completes, so a broken SSE stream is
 * counted as a failure. A 4xx response is not retried and is recorded as a
 * downstream success because the upstream produced a valid response.
 */
@Component
@RequiredArgsConstructor
public class StreamingProxyExecutor {

    private final CircuitBreakerService circuitBreakerService;

    public Mono<StreamExecution> execute(List<ProxyTarget> targets, AuthContext auth, String scope,
                                         Function<ProxyTarget, Mono<UpstreamStream>> opener) {
        AttemptState state = new AttemptState();
        return attempt(targets, 0, auth, scope, opener, state);
    }

    private Mono<StreamExecution> attempt(List<ProxyTarget> targets, int index, AuthContext auth, String scope,
                                          Function<ProxyTarget, Mono<UpstreamStream>> opener, AttemptState state) {
        if (index >= targets.size()) {
            return Mono.just(state.failure(targets));
        }
        ProxyTarget target = targets.get(index);
        state.lastTarget = target;
        state.attempts = index + 1;
        return circuitBreakerService.before(auth, target.circuitKey(), scope)
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        state.anyCircuitOpen = true;
                        state.circuitRetryAfterMs = state.circuitRetryAfterMs == 0 ? decision.retryAfterMs()
                                : Math.min(state.circuitRetryAfterMs, decision.retryAfterMs());
                        return attempt(targets, index + 1, auth, scope, opener, state);
                    }
                    return opener.apply(target)
                            .flatMap(stream -> {
                                if (stream.status() >= 500 || stream.status() == 429) {
                                    state.lastError = new GatewayException(HttpStatus.BAD_GATEWAY,
                                            GatewayErrorCodes.UPSTREAM_ERROR,
                                            "Upstream returned HTTP " + stream.status());
                                    return circuitBreakerService.record(auth, target.circuitKey(), false)
                                            .then(attempt(targets, index + 1, auth, scope, opener, state));
                                }
                                if (stream.successful()) {
                                    return Mono.just(new StreamExecution(target, stream, null, target.fallback(), true,
                                            state.attempts));
                                }
                                return circuitBreakerService.record(auth, target.circuitKey(), true)
                                        .thenReturn(new StreamExecution(target, stream, null, target.fallback(), false,
                                                state.attempts));
                            })
                            .onErrorResume(error -> {
                                GatewayException mapped = mapError(error);
                                state.lastError = mapped;
                                return circuitBreakerService.record(auth, target.circuitKey(), false)
                                        .then(attempt(targets, index + 1, auth, scope, opener, state));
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

        private StreamExecution failure(List<ProxyTarget> targets) {
            ProxyTarget target = lastTarget != null ? lastTarget
                    : (targets == null || targets.isEmpty() ? null : targets.get(0));
            if (lastError != null) {
                return new StreamExecution(target, null, lastError, target != null && target.fallback(), false,
                        attempts);
            }
            if (anyCircuitOpen) {
                int retryAfter = (int) Math.max(1, (circuitRetryAfterMs + 999) / 1000);
                return new StreamExecution(target, null, new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                        GatewayErrorCodes.CIRCUIT_OPEN, "All upstream routes are circuit-open", retryAfter),
                        target != null && target.fallback(), false, attempts);
            }
            return new StreamExecution(target, null, new GatewayException(HttpStatus.BAD_GATEWAY,
                    GatewayErrorCodes.UPSTREAM_ERROR, "No upstream target was available"), false, false, attempts);
        }
    }
}
