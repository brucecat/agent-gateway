package io.agentgateway.dataplane.proxy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.api.ErrorEnvelope;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.support.GatewayErrors;
import io.agentgateway.dataplane.support.GatewayException;
import io.agentgateway.dataplane.token.SseUsageAccumulator;
import io.agentgateway.dataplane.token.TokenEstimator;
import io.agentgateway.dataplane.token.TokenUsage;
import io.agentgateway.dataplane.token.UsageExtractor;
import io.agentgateway.dataplane.usage.RequestTracker;
import io.agentgateway.dataplane.usage.UsageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Writes one upstream SSE response to the client. Timeouts, token accounting,
 * usage finalization and the route circuit outcome are all handled after the
 * upstream 2xx response has been accepted.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StreamProxyService {

    private final CircuitBreakerService circuitBreakerService;
    private final UsageService usageService;
    private final GatewayMetrics metrics;
    private final UsageExtractor usageExtractor;
    private final ObjectMapper objectMapper;
    private final DataPlaneProperties properties;

    public Mono<Void> proxy(ServerWebExchange exchange, RequestTracker tracker, AuthContext auth, ProxyTarget target,
                            UpstreamStream upstream, long inputEstimate, boolean hitl, boolean degraded,
                            Map<String, String> extraHeaders) {
        ServerHttpResponse response = exchange.getResponse();
        HttpStatus upstreamStatus = HttpStatus.resolve(upstream.status());
        response.setStatusCode(upstreamStatus == null ? HttpStatus.OK : upstreamStatus);
        MediaType contentType = upstream.headers().getContentType();
        response.getHeaders().setContentType(contentType == null ? MediaType.TEXT_EVENT_STREAM : contentType);
        response.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        response.getHeaders().set("X-Accel-Buffering", "no");
        if (target != null) {
            response.getHeaders().set("X-Gateway-Route", target.label());
        }
        if (degraded) {
            response.getHeaders().set("X-Gateway-Degraded", "upstream-fallback");
        }
        if (extraHeaders != null) {
            extraHeaders.forEach((name, value) -> response.getHeaders().set(name, value));
        }

        tracker.setRoute(target == null ? tracker.getRoute() : target.label());
        tracker.setDegraded(degraded);
        tracker.setStreamOpened(true);
        metrics.recordStreamOpened(auth.tenantId());
        log.debug("Opening SSE proxy for {} request {} route {}", auth.tenantId(), tracker.getRequestId(),
                target == null ? "unknown" : target.label());

        SseUsageAccumulator accumulator = new SseUsageAccumulator(objectMapper, usageExtractor,
                (int) Math.min(Integer.MAX_VALUE, properties.getProxy().getMaxParseBytes()));
        AtomicReference<Long> ttftMs = new AtomicReference<>();
        AtomicBoolean firstToken = new AtomicBoolean(false);
        AtomicReference<GatewayException> streamError = new AtomicReference<>();
        AtomicReference<Throwable> writeError = new AtomicReference<>();

        long elapsed = Math.max(0, (System.nanoTime() - tracker.getStartNanos()) / 1_000_000L);
        long remainingFirst = Math.max(1, auth.policy().getFirstTokenTimeoutMs() - elapsed);
        long remainingOverall = Math.max(1, auth.policy().getRequestTimeoutMs() - elapsed);
        Flux<DataBuffer> timed = StreamTimeouts.apply(upstream.body(), remainingFirst, remainingOverall);
        Flux<DataBuffer> outbound = timed
                .doOnNext(buffer -> {
                    if (firstToken.compareAndSet(false, true)) {
                        ttftMs.set(Math.max(0, (System.nanoTime() - tracker.getStartNanos()) / 1_000_000L));
                    }
                    accumulator.accept(readBytes(buffer));
                })
                .onErrorResume(error -> {
                    GatewayException gatewayError = GatewayErrors.normalize(error);
                    streamError.set(gatewayError);
                    return Flux.just(errorFrame(response, tracker, gatewayError));
                });

        return response.writeWith(outbound)
                .doOnError(error -> writeError.set(error))
                .doOnSuccess(ignored -> log.debug("SSE writeWith completed for request {}", tracker.getRequestId()))
                .then(Mono.defer(() -> finalizeStream(tracker, auth, target, accumulator, inputEstimate, ttftMs.get(),
                        degraded, hitl, streamError.get())))
                .doFinally(signal -> {
                    log.debug("SSE doFinally {} for request {} finalized={}", signal, tracker.getRequestId(),
                            tracker.isFinalized());
                    if (signal != SignalType.ON_COMPLETE && !tracker.isFinalized()) {
                        Throwable error = writeError.get();
                        GatewayException gatewayError = error != null ? GatewayErrors.normalize(error)
                                : new GatewayException(HttpStatus.REQUEST_TIMEOUT,
                                io.agentgateway.common.GatewayErrorCodes.CLIENT_CANCELLED,
                                "Client disconnected before the stream completed");
                        finalizeStream(tracker, auth, target, accumulator, inputEstimate, ttftMs.get(), degraded, hitl,
                                gatewayError).subscribe(ignored -> { },
                                failure -> log.warn("Stream finalization failed: {}", failure.getMessage()));
                    }
                });
    }

    private Mono<Void> finalizeStream(RequestTracker tracker, AuthContext auth, ProxyTarget target,
                                      SseUsageAccumulator accumulator, long inputEstimate, Long ttftMs,
                                      boolean degraded, boolean hitl, GatewayException error) {
        log.debug("Finalizing SSE request {} error={}", tracker.getRequestId(), error == null ? "none" : error.getCode());
        if (!tracker.claimFinalization()) {
            log.debug("SSE request {} was already finalized", tracker.getRequestId());
            return Mono.empty();
        }
        SseUsageAccumulator.StreamResult result = accumulator.finish();
        GatewayException effectiveError = error;
        if (effectiveError == null && result.errorCode() != null) {
            effectiveError = new GatewayException(HttpStatus.BAD_GATEWAY, result.errorCode(),
                    result.errorMessage() == null ? "Upstream reported a stream error" : result.errorMessage());
        }
        if (effectiveError != null) {
            int status = effectiveError.getStatus().value();
            Mono<Void> routeOutcome = target == null ? Mono.empty()
                    : circuitBreakerService.record(auth, target.circuitKey(), false);
            return routeOutcome.then(usageService.failureOnClaimed(tracker, status, effectiveError.getCode(), 0, 0, 0,
                    ttftMs, degraded, hitl, true));
        }
        TokenUsage parsed = result.usage();
        long input = parsed != null && parsed.inputTokens() > 0 ? parsed.inputTokens() : inputEstimate;
        long output = parsed != null && parsed.outputTokens() > 0 ? parsed.outputTokens()
                : result.estimatedOutputTokens();
        int toolCalls = (int) Math.min(Integer.MAX_VALUE, result.toolCalls());
        Mono<Void> routeOutcome = target == null ? Mono.empty()
                : circuitBreakerService.record(auth, target.circuitKey(), true);
        return routeOutcome.then(usageService.successOnClaimed(tracker, 200, input, output, toolCalls, ttftMs,
                degraded, hitl));
    }

    private DataBuffer errorFrame(ServerHttpResponse response, RequestTracker tracker, GatewayException error) {
        byte[] payload;
        try {
            payload = objectMapper.writeValueAsBytes(ErrorEnvelope.of(error.getCode(), error.getMessage(),
                    tracker.getTraceId(), error.getRetryAfterSeconds()));
        } catch (JsonProcessingException ex) {
            payload = ("{\"error\":{\"code\":\"" + error.getCode() + "\"}}").getBytes(StandardCharsets.UTF_8);
        }
        String frame = "event: error\ndata: " + new String(payload, StandardCharsets.UTF_8) + "\n\n";
        return response.bufferFactory().wrap(frame.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readBytes(DataBuffer buffer) {
        ByteBuffer byteBuffer = buffer.asByteBuffer();
        byte[] bytes = new byte[byteBuffer.remaining()];
        byteBuffer.get(bytes);
        return bytes;
    }
}
