package io.agentgateway.dataplane.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.model.AgentRunRequest;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.auth.AuthService;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.events.EventPublisher;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.policy.PermissionService;
import io.agentgateway.dataplane.quota.QuotaService;
import io.agentgateway.dataplane.routing.Operation;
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
import org.springframework.web.util.UriComponentsBuilder;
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
public class AgentService {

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

    public Mono<ResponseEntity<byte[]>> run(ServerWebExchange exchange, AgentRunRequest request) {
        RequestTracker tracker = new RequestTracker(exchange);
        Mono<ResponseEntity<byte[]>> flow = authService.authenticate(exchange)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    tracker.setAgentId(request.agentId());
                    String model = blankToNull(request.model());
                    tracker.setModel(model == null ? "none" : model);
                    permissionService.requireAgent(auth, request.agentId());
                    if (model != null) {
                        permissionService.requireModel(auth, model);
                    }
                    if (!request.hasPrompt()) {
                        throw new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                                "input or messages is required");
                    }
                    if (request.maxTokens() != null && request.maxTokens() <= 0) {
                        throw new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                                "max_tokens must be positive when provided");
                    }
                    List<ProxyTarget> targets = routeResolver.resolveAgent(auth, request.agentId(), Operation.RUN);
                    tracker.setRoute(targets.get(0).label());
                    long inputEstimate = TokenEstimator.estimateAgentInput(request);
                    long reservation = TokenEstimator.estimateReservation(inputEstimate, request.maxTokens(),
                            auth.policy());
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
                                            Map<String, Object> body = agentBody(request, auth, tracker);
                                            Function<ProxyTarget, Mono<UpstreamResponse>> sender = target -> {
                                                Map<String, String> headers = headerFactory.headers(exchange, auth, tracker,
                                                        MediaType.APPLICATION_JSON_VALUE);
                                                headers.put("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                                                return upstreamClient.postJson(target.url(), headers, body,
                                                        auth.policy().getRequestTimeoutMs(),
                                                        auth.policy().getConnectTimeoutMs());
                                            };
                                            return proxyExecutor.execute(targets, auth, "agent", sender);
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

    public Mono<Void> stream(ServerWebExchange exchange, String agentId, String input, String modelRaw,
                             Integer maxTokens, String sessionId) {
        RequestTracker tracker = new RequestTracker(exchange);
        tracker.setStream(true);
        String model = blankToNull(modelRaw);
        Mono<Void> flow = authService.authenticate(exchange)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    tracker.setAgentId(agentId);
                    tracker.setModel(model == null ? "none" : model);
                    permissionService.requireAgent(auth, agentId);
                    if (model != null) {
                        permissionService.requireModel(auth, model);
                    }
                    if (input == null || input.isBlank()) {
                        throw new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                                "input is required for streaming");
                    }
                    if (maxTokens != null && maxTokens <= 0) {
                        throw new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                                "max_tokens must be positive when provided");
                    }
                    List<ProxyTarget> targets = routeResolver.resolveAgent(auth, agentId, Operation.STREAM);
                    tracker.setRoute(targets.get(0).label());
                    long inputEstimate = TokenEstimator.estimateText(input) + 8;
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
                                                UriComponentsBuilder builder = UriComponentsBuilder
                                                        .fromUriString(target.url())
                                                        .queryParam("input", input);
                                                if (model != null) {
                                                    builder.queryParam("model", model);
                                                }
                                                if (maxTokens != null) {
                                                    builder.queryParam("max_tokens", maxTokens);
                                                }
                                                if (sessionId != null) {
                                                    builder.queryParam("session_id", sessionId);
                                                }
                                                Map<String, String> headers = headerFactory.headers(exchange, auth, tracker,
                                                        MediaType.TEXT_EVENT_STREAM_VALUE);
                                                long elapsed = Math.max(0, (System.nanoTime() - tracker.getStartNanos())
                                                        / 1_000_000L);
                                                long firstTokenBudget = Math.max(1,
                                                        auth.policy().getFirstTokenTimeoutMs() - elapsed);
                                                return upstreamClient.getStream(builder.build().encode().toUriString(),
                                                                headers, auth.policy().getConnectTimeoutMs())
                                                        .timeout(Duration.ofMillis(firstTokenBudget))
                                                        .onErrorMap(TimeoutException.class, ex ->
                                                                new GatewayException(HttpStatus.GATEWAY_TIMEOUT,
                                                                        GatewayErrorCodes.FIRST_TOKEN_TIMEOUT,
                                                                        "No upstream response within first-token budget"));
                                            };
                                            return streamingProxyExecutor.execute(targets, auth, "agent", opener)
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
        }
        tracker.setDegraded(execution.degraded());
        if (execution.error() != null) {
            return Mono.error(execution.error());
        }
        UpstreamStream stream = execution.stream();
        if (stream == null) {
            return Mono.error(new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "No stream response was produced"));
        }
        if (!stream.successful()) {
            GatewayException error = new GatewayException(HttpStatus.valueOf(stream.status()),
                    GatewayErrorCodes.UPSTREAM_ERROR, "Upstream returned HTTP " + stream.status());
            return usageService.failure(tracker, stream.status(), error.getCode(), 0, 0, 0, null,
                            execution.degraded(), false, false)
                    .then(Mono.error(error));
        }
        Map<String, String> extraHeaders = new LinkedHashMap<>();
        if (execution.degraded()) {
            extraHeaders.put("X-Gateway-Degraded", "agent-fallback");
        }
        return streamProxyService.proxy(exchange, tracker, auth, execution.target(), stream, inputEstimate, false,
                execution.degraded(), extraHeaders);
    }

    private Mono<ResponseEntity<byte[]>> handleExecution(ProxyExecution execution, RequestTracker tracker,
                                                         long inputEstimate) {
        if (execution.target() != null) {
            tracker.setRoute(execution.target().label());
        }
        tracker.setDegraded(execution.degraded());
        UpstreamResponse response = execution.response();
        if (response == null) {
            return Mono.error(execution.error() == null
                    ? new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "Upstream request failed")
                    : execution.error());
        }
        if (response.successful()) {
            JsonNode root = parseJson(response.body());
            TokenUsage parsed = usageExtractor.extract(root);
            long input = parsed != null && parsed.inputTokens() > 0 ? parsed.inputTokens() : inputEstimate;
            long output = parsed != null && parsed.outputTokens() > 0 ? parsed.outputTokens()
                    : TokenEstimator.estimateResponseOutput(root);
            int toolCalls = (int) Math.min(Integer.MAX_VALUE, TokenEstimator.countToolCalls(root));
            return usageService.success(tracker, response.status(), input, output, toolCalls, null,
                            execution.degraded(), false)
                    .thenReturn(buildResponse(execution));
        }
        if (response.status() >= 400 && response.status() < 500) {
            GatewayException error = new GatewayException(HttpStatus.valueOf(response.status()),
                    GatewayErrorCodes.UPSTREAM_ERROR, "Upstream returned HTTP " + response.status());
            return usageService.failure(tracker, response.status(), error.getCode(), 0, 0, 0, null,
                            execution.degraded(), false, false)
                    .then(Mono.error(error));
        }
        return Mono.error(new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                "Upstream returned HTTP " + response.status()));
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
        }
        if (execution.degraded()) {
            builder.header("X-Gateway-Degraded", "agent-fallback");
        }
        return builder.body(response.body());
    }

    private Map<String, Object> agentBody(AgentRunRequest request, AuthContext auth, RequestTracker tracker) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenant_id", auth.tenantId());
        body.put("agent_id", request.agentId());
        body.put("trace_id", tracker.getTraceId());
        if (request.input() != null) {
            body.put("input", request.input());
        }
        if (request.messages() != null) {
            body.put("messages", request.messages());
        }
        if (request.model() != null && !request.model().isBlank()) {
            body.put("model", request.model());
        }
        if (request.sessionId() != null) {
            body.put("session_id", request.sessionId());
        }
        if (request.metadata() != null) {
            body.put("metadata", request.metadata());
        }
        if (request.maxTokens() != null) {
            body.put("max_tokens", request.maxTokens());
        }
        return body;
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

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
