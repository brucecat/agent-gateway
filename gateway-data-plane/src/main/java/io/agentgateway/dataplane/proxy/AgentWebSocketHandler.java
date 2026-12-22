package io.agentgateway.dataplane.proxy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.api.ErrorEnvelope;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.auth.AuthService;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.policy.PermissionService;
import io.agentgateway.dataplane.quota.QuotaService;
import io.agentgateway.dataplane.routing.Operation;
import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.routing.RouteResolver;
import io.agentgateway.dataplane.support.GatewayErrors;
import io.agentgateway.dataplane.support.GatewayException;
import io.agentgateway.dataplane.support.TraceSupport;
import io.agentgateway.dataplane.token.TokenEstimator;
import io.agentgateway.dataplane.token.TokenUsage;
import io.agentgateway.dataplane.token.UsageExtractor;
import io.agentgateway.dataplane.token.WebSocketUsageAccumulator;
import io.agentgateway.dataplane.usage.RequestTracker;
import io.agentgateway.dataplane.usage.UsageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.socket.CloseStatus;
import org.springframework.web.reactive.socket.HandshakeInfo;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.netty.http.client.HttpClient;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * WebSocket pass-through for Agent sessions. Authentication, permissions,
 * route/circuit selection, admission control and token accounting are all
 * applied on connect; text/binary frames are relayed unchanged after that.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentWebSocketHandler implements WebSocketHandler {

    private final AuthService authService;
    private final PermissionService permissionService;
    private final RouteResolver routeResolver;
    private final QuotaService quotaService;
    private final CircuitBreakerService circuitBreakerService;
    private final UsageService usageService;
    private final UpstreamHeaderFactory headerFactory;
    private final DataPlaneProperties properties;
    private final GatewayMetrics metrics;
    private final UsageExtractor usageExtractor;
    private final ObjectMapper objectMapper;

    @Override
    public Mono<Void> handle(WebSocketSession session) {
        HandshakeInfo info = session.getHandshakeInfo();
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUri(info.getUri()).build().getQueryParams();
        String clientIp = clientIp(info);
        TraceSupport.TraceIds trace = TraceSupport.resolve(info.getHeaders().getFirst("X-Trace-Id"),
                info.getHeaders().getFirst("traceparent"));
        RequestTracker tracker = new RequestTracker(trace.traceId(), trace.traceParent(), UUID.randomUUID().toString(),
                System.nanoTime(), "WS", "/v1/agent/ws");
        tracker.setStream(true);
        Mono<Void> flow = authService.authenticate(info.getHeaders(), clientIp)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    String agentId = first(query, "agent_id");
                    if (agentId == null || agentId.isBlank()) {
                        throw new GatewayException(org.springframework.http.HttpStatus.BAD_REQUEST,
                                GatewayErrorCodes.INVALID_INPUT, "agent_id query parameter is required");
                    }
                    String queryInput = first(query, "input");
                    String input = queryInput == null ? first(query, "prompt") : queryInput;
                    String model = first(query, "model");
                    Integer maxTokens = parseMaxTokens(first(query, "max_tokens"));
                    String sessionId = first(query, "session_id");
                    tracker.setAgentId(agentId);
                    tracker.setModel(model == null ? "none" : model);
                    permissionService.requireAgent(auth, agentId);
                    if (model != null) {
                        permissionService.requireModel(auth, model);
                    }
                    List<ProxyTarget> targets = routeResolver.resolveAgent(auth, agentId, Operation.WEBSOCKET);
                    tracker.setRoute(targets.get(0).label());
                    long inputEstimate = TokenEstimator.estimateText(input == null ? "" : input) + 8;
                    long reservation = TokenEstimator.estimateReservation(inputEstimate, maxTokens, auth.policy());
                    return quotaService.admit(auth, tracker.getRequestId(), reservation, true, true, true)
                            .flatMap(admission -> {
                                tracker.setAdmission(admission);
                                return circuitBreakerService.beforeTenant(auth)
                                        .flatMap(decision -> {
                                            if (!decision.allowed()) {
                                                int retry = (int) Math.max(1, (decision.retryAfterMs() + 999) / 1000);
                                                return Mono.error(new GatewayException(
                                                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                                                        GatewayErrorCodes.TENANT_CIRCUIT_OPEN,
                                                        "Tenant circuit is open", retry));
                                            }
                                            tracker.setTenantCircuitProbeAllowed(true);
                                            ConnectContext context = new ConnectContext(session, info, auth, tracker, agentId,
                                                    input, model, maxTokens, sessionId, inputEstimate, targets);
                                            return connect(context, 0, null);
                                        });
                            });
                });
        return flow.onErrorResume(error -> failClient(session, tracker, error));
    }

    private Mono<Void> connect(ConnectContext context, int index, GatewayException lastError) {
        if (index >= context.targets.size()) {
            GatewayException error = lastError != null ? lastError
                    : new GatewayException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    GatewayErrorCodes.CIRCUIT_OPEN, "All WebSocket routes are circuit-open", 1);
            return Mono.error(error);
        }
        ProxyTarget target = context.targets.get(index);
        return circuitBreakerService.before(context.auth, target.circuitKey(), "agent")
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        return connect(context, index + 1, lastError);
                    }
                    AtomicBoolean connected = new AtomicBoolean(false);
                    context.tracker.setRoute(target.label());
                    HttpHeaders headers = new HttpHeaders();
                    headerFactory.headers(context.handshake.getHeaders(), context.auth, context.tracker, "*/*")
                            .forEach(headers::set);
                    URI uri = upstreamUri(target.url(), context);
                    HttpClient httpClient = HttpClient.create()
                            .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS,
                                    Math.max(100, context.auth.policy().getConnectTimeoutMs()))
                            .responseTimeout(Duration.ofMillis(Math.max(1000,
                                    context.auth.policy().getFirstTokenTimeoutMs())));
                    ReactorNettyWebSocketClient client = new ReactorNettyWebSocketClient(httpClient);
                    client.setMaxFramePayloadLength((int) Math.min(Integer.MAX_VALUE,
                            properties.getProxy().getMaxParseBytes()));
                    return client.execute(uri, headers, upstreamSession -> {
                                connected.set(true);
                                return handleConnected(context, target, upstreamSession);
                            })
                            .onErrorResume(error -> {
                                if (!connected.get()) {
                                    GatewayException mapped = GatewayErrors.normalize(error);
                                    return circuitBreakerService.record(context.auth, target.circuitKey(), false)
                                            .then(Mono.defer(() -> connect(context, index + 1, mapped)));
                                }
                                return Mono.error(error);
                            });
                });
    }

    private Mono<Void> handleConnected(ConnectContext context, ProxyTarget target, WebSocketSession upstreamSession) {
        AuthContext auth = context.auth;
        RequestTracker tracker = context.tracker;
        tracker.setRoute(target.label());
        tracker.setDegraded(target.fallback());
        tracker.setStreamOpened(true);
        metrics.recordStreamOpened(auth.tenantId());
        WebSocketUsageAccumulator accumulator = new WebSocketUsageAccumulator(objectMapper, usageExtractor);
        AtomicReference<Long> ttft = new AtomicReference<>();
        AtomicReference<GatewayException> streamError = new AtomicReference<>();
        AtomicReference<Throwable> relayError = new AtomicReference<>();
        WebSocketSession clientSession = context.clientSession;

        Mono<Void> clientToUpstream = clientSession.receive()
                .map(message -> copyMessage(upstreamSession, message))
                .filter(java.util.Objects::nonNull)
                .as(upstreamSession::send)
                .doFinally(signal -> upstreamSession.close().subscribe(ignored -> { },
                        error -> { }));
        Mono<Void> upstreamToClient = upstreamSession.receive()
                .doOnNext(message -> {
                    if (message.getType() == WebSocketMessage.Type.TEXT) {
                        ttft.compareAndSet(null, Math.max(0, (System.nanoTime() - tracker.getStartNanos())
                                / 1_000_000L));
                        accumulator.accept(message.getPayloadAsText());
                    }
                })
                .map(message -> copyMessage(clientSession, message))
                .filter(java.util.Objects::nonNull)
                .as(clientSession::send)
                .doFinally(signal -> clientSession.close().subscribe(ignored -> { },
                        error -> { }));

        Mono<Void> relay = Mono.when(clientToUpstream, upstreamToClient)
                .timeout(Duration.ofMillis(Math.max(100, auth.policy().getRequestTimeoutMs())))
                .doOnError(error -> {
                    relayError.set(error);
                    streamError.set(GatewayErrors.normalize(error));
                })
                .doFinally(signal -> {
                    upstreamSession.close().subscribe(ignored -> { }, ignored -> { });
                    clientSession.close().subscribe(ignored -> { }, ignored -> { });
                });
        return relay
                .then(Mono.defer(() -> finalizeWs(context, target, accumulator, ttft.get(), streamError.get())))
                .doFinally(signal -> {
                    if (signal != SignalType.ON_COMPLETE && !tracker.isFinalized()) {
                        GatewayException error = streamError.get() != null ? streamError.get()
                                : new GatewayException(org.springframework.http.HttpStatus.REQUEST_TIMEOUT,
                                GatewayErrorCodes.CLIENT_CANCELLED, "WebSocket connection closed unexpectedly");
                        finalizeWs(context, target, accumulator, ttft.get(), error).subscribe(ignored -> { },
                                failure -> log.warn("WebSocket finalization failed: {}", failure.getMessage()));
                    }
                });
    }

    private Mono<Void> finalizeWs(ConnectContext context, ProxyTarget target, WebSocketUsageAccumulator accumulator,
                                  Long ttftMs, GatewayException error) {
        RequestTracker tracker = context.tracker;
        if (!tracker.claimFinalization()) {
            return Mono.empty();
        }
        WebSocketUsageAccumulator.Result result = accumulator.finish();
        if (error != null) {
            Mono<Void> routeOutcome = circuitBreakerService.record(context.auth, target.circuitKey(), false);
            return routeOutcome.then(usageService.failureOnClaimed(tracker, error.getStatus().value(), error.getCode(),
                    0, 0, 0, ttftMs, target.fallback(), false, true));
        }
        TokenUsage parsed = result.usage();
        long input = parsed != null && parsed.inputTokens() > 0 ? parsed.inputTokens() : context.inputEstimate;
        long output = parsed != null && parsed.outputTokens() > 0 ? parsed.outputTokens()
                : result.estimatedOutputTokens();
        int toolCalls = (int) Math.min(Integer.MAX_VALUE, result.toolCalls());
        Mono<Void> routeOutcome = circuitBreakerService.record(context.auth, target.circuitKey(), true);
        return routeOutcome.then(usageService.successOnClaimed(tracker, 200, input, output, toolCalls, ttftMs,
                target.fallback(), false));
    }

    private Mono<Void> failClient(WebSocketSession session, RequestTracker tracker, Throwable error) {
        GatewayException gatewayError = GatewayErrors.normalize(error);
        Mono<Void> finalize = usageService.failure(tracker, gatewayError.getStatus().value(), gatewayError.getCode(),
                        0, 0, 0, null, tracker.isDegraded(), tracker.isHitl(),
                        GatewayErrors.isUpstreamFailure(gatewayError))
                .onErrorResume(ignored -> Mono.empty());
        Mono<Void> notify = Mono.defer(() -> {
            if (!session.isOpen()) {
                return Mono.empty();
            }
            byte[] payload;
            try {
                payload = objectMapper.writeValueAsBytes(ErrorEnvelope.of(gatewayError.getCode(),
                        gatewayError.getMessage(), tracker.getTraceId(), gatewayError.getRetryAfterSeconds()));
            } catch (Exception ex) {
                payload = ("{\"error\":{\"code\":\"" + gatewayError.getCode() + "\"}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            WebSocketMessage message = session.textMessage(new String(payload,
                    java.nio.charset.StandardCharsets.UTF_8));
            return session.send(Mono.just(message)).onErrorResume(ignored -> Mono.empty());
        });
        return finalize.then(notify)
                .then(session.close(closeStatus(gatewayError)).onErrorResume(ignored -> Mono.empty()));
    }

    private URI upstreamUri(String baseUrl, ConnectContext context) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(baseUrl);
        if (context.input != null) {
            builder.queryParam("input", context.input);
        }
        if (context.model != null) {
            builder.queryParam("model", context.model);
        }
        if (context.maxTokens != null) {
            builder.queryParam("max_tokens", context.maxTokens);
        }
        if (context.sessionId != null) {
            builder.queryParam("session_id", context.sessionId);
        }
        return URI.create(builder.build().encode().toUriString());
    }

    private static WebSocketMessage copyMessage(WebSocketSession target, WebSocketMessage message) {
        return switch (message.getType()) {
            case TEXT -> target.textMessage(message.getPayloadAsText());
            case BINARY -> target.binaryMessage(factory -> message.getPayload());
            default -> null;
        };
    }

    private CloseStatus closeStatus(GatewayException error) {
        int status = error.getStatus().value();
        if (status == 401 || status == 403) {
            return CloseStatus.POLICY_VIOLATION;
        }
        if (status == 400 || status == 413) {
            return CloseStatus.BAD_DATA;
        }
        if (status == 429 || status == 503) {
            return CloseStatus.SERVICE_OVERLOAD;
        }
        return CloseStatus.SERVER_ERROR;
    }

    private String clientIp(HandshakeInfo info) {
        if (properties.getSecurity().isTrustForwardedHeaders()) {
            String forwarded = info.getHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
        }
        InetSocketAddress remote = info.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "unknown";
        }
        return remote.getAddress().getHostAddress();
    }

    private static String first(MultiValueMap<String, String> query, String name) {
        String value = query.getFirst(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Integer parseMaxTokens(String value) {
        if (value == null) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed <= 0) {
                throw new GatewayException(org.springframework.http.HttpStatus.BAD_REQUEST,
                        GatewayErrorCodes.INVALID_INPUT, "max_tokens must be positive");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new GatewayException(org.springframework.http.HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                    "max_tokens must be an integer");
        }
    }

    private static final class ConnectContext {
        private final WebSocketSession clientSession;
        private final HandshakeInfo handshake;
        private final AuthContext auth;
        private final RequestTracker tracker;
        private final String agentId;
        private final String input;
        private final String model;
        private final Integer maxTokens;
        private final String sessionId;
        private final long inputEstimate;
        private final List<ProxyTarget> targets;

        private ConnectContext(WebSocketSession clientSession, HandshakeInfo handshake, AuthContext auth,
                               RequestTracker tracker, String agentId, String input, String model, Integer maxTokens,
                               String sessionId, long inputEstimate, List<ProxyTarget> targets) {
            this.clientSession = clientSession;
            this.handshake = handshake;
            this.auth = auth;
            this.tracker = tracker;
            this.agentId = agentId;
            this.input = input;
            this.model = model;
            this.maxTokens = maxTokens;
            this.sessionId = sessionId;
            this.inputEstimate = inputEstimate;
            this.targets = targets;
        }
    }
}
