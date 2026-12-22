package io.agentgateway.dataplane.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.auth.AuthService;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.policy.PermissionService;
import io.agentgateway.dataplane.quota.QuotaService;
import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.routing.RouteResolver;
import io.agentgateway.dataplane.support.GatewayErrors;
import io.agentgateway.dataplane.support.GatewayException;
import io.agentgateway.dataplane.token.TokenEstimator;
import io.agentgateway.dataplane.token.TokenUsage;
import io.agentgateway.dataplane.token.UsageExtractor;
import io.agentgateway.dataplane.usage.RequestTracker;
import io.agentgateway.dataplane.usage.UsageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

@Slf4j
@Service
@RequiredArgsConstructor
public class LlmService {

    private final AuthService authService;
    private final PermissionService permissionService;
    private final RouteResolver routeResolver;
    private final QuotaService quotaService;
    private final CircuitBreakerService circuitBreakerService;
    private final ProxyExecutor proxyExecutor;
    private final StreamingProxyExecutor streamingProxyExecutor;
    private final StreamProxyService streamProxyService;
    private final UpstreamClient upstreamClient;
    private final UpstreamHeaderFactory headerFactory;
    private final UsageService usageService;
    private final UsageExtractor usageExtractor;
    private final ObjectMapper objectMapper;

    public Mono<ResponseEntity<byte[]>> chat(ServerWebExchange exchange, JsonNode body) {
        RequestTracker tracker = new RequestTracker(exchange);
        String requestedModel = text(body, "model");
        Integer maxTokens = intValue(body, "max_tokens", "max_completion_tokens");
        Mono<ResponseEntity<byte[]>> flow = authService.authenticate(exchange)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    tracker.setAgentId("llm");
                    if (requestedModel == null || requestedModel.isBlank()) {
                        throw new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                                "model is required");
                    }
                    tracker.setModel(requestedModel);
                    permissionService.requireModel(auth, requestedModel);
                    List<ProxyTarget> targets = routeResolver.resolveModel(auth, requestedModel);
                    tracker.setRoute(targets.get(0).label());
                    long inputEstimate = TokenEstimator.estimateLlmInput(body);
                    long reservation = TokenEstimator.estimateReservation(inputEstimate, maxTokens, auth.policy());
                    return quotaService.admit(auth, tracker.getRequestId(), reservation, false, true, true)
                            .flatMap(admission -> {
                                tracker.setAdmission(admission);
                                return circuitBreakerService.beforeTenant(auth)
                                        .flatMap(decision -> {
                                            if (!decision.allowed()) {
                                                int retry = (int) Math.max(1, (decision.retryAfterMs() + 999) / 1000);
                                                return Mono.error(new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                                                        GatewayErrorCodes.TENANT_CIRCUIT_OPEN,
                                                        "Tenant circuit is open", retry));
                                            }
                                            tracker.setTenantCircuitProbeAllowed(true);
                                            Function<ProxyTarget, Mono<UpstreamResponse>> sender = target -> {
                                                Map<String, String> headers = headerFactory.headers(exchange, auth, tracker,
                                                        MediaType.APPLICATION_JSON_VALUE);
                                                headers.put("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                                                return upstreamClient.postJson(target.url(), headers, body,
                                                        auth.policy().getRequestTimeoutMs(),
                                                        auth.policy().getConnectTimeoutMs());
                                            };
                                            return proxyExecutor.execute(targets, auth, "llm", sender);
                                        })
                                        .flatMap(execution -> handleExecution(execution, tracker, inputEstimate));
                            });
                });
        return flow.onErrorResume(error -> finalizeError(tracker, error));
    }

    private Mono<Void> finalizeStreamError(RequestTracker tracker, Throwable error) {
        GatewayException gatewayError = GatewayErrors.normalize(error);
        return usageService.failure(tracker, gatewayError.getStatus().value(), gatewayError.getCode(), 0, 0, 0, null,
                        tracker.isDegraded(), tracker.isHitl(), GatewayErrors.isUpstreamFailure(gatewayError))
                .then(Mono.error(gatewayError));
    }

    public Mono<Void> stream(ServerWebExchange exchange, JsonNode body) {
        RequestTracker tracker = new RequestTracker(exchange);
        tracker.setStream(true);
        tracker.setAgentId("llm");
        String requestedModel = text(body, "model");
        Integer maxTokens = intValue(body, "max_tokens", "max_completion_tokens");
        Mono<Void> flow = authService.authenticate(exchange)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    if (requestedModel == null || requestedModel.isBlank()) {
                        throw new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                                "model is required");
                    }
                    tracker.setModel(requestedModel);
                    permissionService.requireModel(auth, requestedModel);
                    List<ProxyTarget> targets = routeResolver.resolveModel(auth, requestedModel);
                    tracker.setRoute(targets.get(0).label());
                    long inputEstimate = TokenEstimator.estimateLlmInput(body);
                    long reservation = TokenEstimator.estimateReservation(inputEstimate, maxTokens, auth.policy());
                    return quotaService.admit(auth, tracker.getRequestId(), reservation, true, true, true)
                            .flatMap(admission -> {
                                tracker.setAdmission(admission);
                                return circuitBreakerService.beforeTenant(auth)
                                        .flatMap(decision -> {
                                            if (!decision.allowed()) {
                                                int retry = (int) Math.max(1, (decision.retryAfterMs() + 999) / 1000);
                                                return Mono.error(new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                                                        GatewayErrorCodes.TENANT_CIRCUIT_OPEN,
                                                        "Tenant circuit is open", retry));
                                            }
                                            tracker.setTenantCircuitProbeAllowed(true);
                                            Function<ProxyTarget, Mono<UpstreamStream>> opener = target -> {
                                                Map<String, String> headers = headerFactory.headers(exchange, auth, tracker,
                                                        MediaType.TEXT_EVENT_STREAM_VALUE);
                                                headers.put("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                                                long elapsed = Math.max(0, (System.nanoTime() - tracker.getStartNanos())
                                                        / 1_000_000L);
                                                long firstTokenBudget = Math.max(1,
                                                        auth.policy().getFirstTokenTimeoutMs() - elapsed);
                                                return upstreamClient.postJsonStream(target.url(), headers, body,
                                                                auth.policy().getConnectTimeoutMs())
                                                        .timeout(Duration.ofMillis(firstTokenBudget))
                                                        .onErrorMap(TimeoutException.class, ex ->
                                                                new GatewayException(HttpStatus.GATEWAY_TIMEOUT,
                                                                        GatewayErrorCodes.FIRST_TOKEN_TIMEOUT,
                                                                        "No upstream response within first-token budget"));
                                            };
                                            return streamingProxyExecutor.execute(targets, auth, "llm", opener)
                                                    .flatMap(execution -> handleStreamExecution(exchange, tracker, auth,
                                                            execution, inputEstimate));
                                        });
                            });
                });
        return flow.onErrorResume(error -> finalizeStreamError(tracker, error));
    }

    private Mono<Void> handleStreamExecution(ServerWebExchange exchange, RequestTracker tracker, AuthContext auth,
                                             StreamExecution execution, long inputEstimate) {
        if (execution.target() != null) {
            tracker.setRoute(execution.target().label());
            if (execution.target().modelName() != null) {
                tracker.setModel(execution.target().modelName());
            }
        }
        tracker.setDegraded(execution.degraded());
        if (execution.error() != null) {
            return Mono.error(execution.error());
        }
        UpstreamStream stream = execution.stream();
        if (stream == null) {
            return Mono.error(new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "No model stream response was produced"));
        }
        if (!stream.successful()) {
            GatewayException error = new GatewayException(HttpStatus.valueOf(stream.status()),
                    GatewayErrorCodes.UPSTREAM_ERROR, "Model upstream returned HTTP " + stream.status());
            return usageService.failure(tracker, stream.status(), error.getCode(), 0, 0, 0, null,
                            execution.degraded(), false, false)
                    .then(Mono.error(error));
        }
        Map<String, String> extraHeaders = new LinkedHashMap<>();
        if (execution.target() != null && execution.target().modelName() != null) {
            extraHeaders.put("X-Gateway-Model", execution.target().modelName());
        }
        if (execution.degraded()) {
            extraHeaders.put("X-Gateway-Degraded", "model-fallback");
        }
        return streamProxyService.proxy(exchange, tracker, auth, execution.target(), stream, inputEstimate, false,
                execution.degraded(), extraHeaders);
    }

    private Mono<ResponseEntity<byte[]>> handleExecution(ProxyExecution execution, RequestTracker tracker,
                                                         long inputEstimate) {
        if (execution.target() != null) {
            tracker.setRoute(execution.target().label());
            if (execution.target().modelName() != null) {
                tracker.setModel(execution.target().modelName());
            }
        }
        tracker.setDegraded(execution.degraded());
        UpstreamResponse response = execution.response();
        if (response == null) {
            return Mono.error(execution.error() == null
                    ? new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "Model upstream request failed")
                    : execution.error());
        }
        if (response.successful()) {
            JsonNode root = parseJson(response.body());
            TokenUsage parsed = usageExtractor.extract(root);
            long input = parsed != null && parsed.inputTokens() > 0 ? parsed.inputTokens() : inputEstimate;
            long output = parsed != null && parsed.outputTokens() > 0 ? parsed.outputTokens()
                    : TokenEstimator.estimateResponseOutput(root);
            return usageService.success(tracker, response.status(), input, output, 0, null,
                            execution.degraded(), false)
                    .thenReturn(buildResponse(execution));
        }
        if (response.status() >= 400 && response.status() < 500) {
            GatewayException error = new GatewayException(HttpStatus.valueOf(response.status()),
                    GatewayErrorCodes.UPSTREAM_ERROR, "Model upstream returned HTTP " + response.status());
            return usageService.failure(tracker, response.status(), error.getCode(), 0, 0, 0, null,
                            execution.degraded(), false, false)
                    .then(Mono.error(error));
        }
        return Mono.error(new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                "Model upstream returned HTTP " + response.status()));
    }

    private Mono<ResponseEntity<byte[]>> finalizeError(RequestTracker tracker, Throwable error) {
        GatewayException gatewayError = GatewayErrors.normalize(error);
        return usageService.failure(tracker, gatewayError.getStatus().value(), gatewayError.getCode(), 0, 0, 0,
                        null, tracker.isDegraded(), tracker.isHitl(), GatewayErrors.isUpstreamFailure(gatewayError))
                .then(Mono.error(gatewayError));
    }

    private ResponseEntity<byte[]> buildResponse(ProxyExecution execution) {
        UpstreamResponse response = execution.response();
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        MediaType contentType = response.headers().getContentType();
        if (contentType != null) {
            builder.contentType(contentType);
        }
        if (execution.target() != null) {
            builder.header("X-Gateway-Route", execution.target().label());
            if (execution.target().modelName() != null) {
                builder.header("X-Gateway-Model", execution.target().modelName());
            }
        }
        if (execution.degraded()) {
            builder.header("X-Gateway-Degraded", "model-fallback");
        }
        return builder.body(response.body());
    }

    private JsonNode parseJson(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        return node != null && node.has(field) && node.get(field).isTextual() ? node.get(field).asText() : null;
    }

    private static Integer intValue(JsonNode node, String... fields) {
        if (node == null) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isNumber()) {
                return value.asInt();
            }
        }
        return null;
    }
}
