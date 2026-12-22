package io.agentgateway.dataplane.usage;

import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.events.EventPublisher;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.quota.QuotaAdmission;
import io.agentgateway.dataplane.quota.QuotaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.UUID;

/**
 * Single place that records request metrics, emits the async usage event,
 * settles/releases quota and records the tenant-level circuit outcome. It is
 * idempotent per RequestTracker.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UsageService {

    private final GatewayMetrics metrics;
    private final EventPublisher eventPublisher;
    private final QuotaService quotaService;
    private final CircuitBreakerService circuitBreakerService;

    public Mono<Void> success(RequestTracker tracker, int status, long inputTokens, long outputTokens,
                              int toolCalls, Long ttftMs, boolean degraded, boolean hitl) {
        return finalizeRequest(tracker, status, null, true, inputTokens, outputTokens, toolCalls, ttftMs, degraded,
                hitl, false, true);
    }

    public Mono<Void> successOnClaimed(RequestTracker tracker, int status, long inputTokens, long outputTokens,
                                       int toolCalls, Long ttftMs, boolean degraded, boolean hitl) {
        return finalizeRequest(tracker, status, null, true, inputTokens, outputTokens, toolCalls, ttftMs, degraded,
                hitl, false, false);
    }

    public Mono<Void> failure(RequestTracker tracker, int status, String errorCode, long inputTokens,
                              long outputTokens, int toolCalls, Long ttftMs, boolean degraded, boolean hitl,
                              boolean upstreamFailure) {
        return finalizeRequest(tracker, status, errorCode, false, inputTokens, outputTokens, toolCalls, ttftMs,
                degraded, hitl, upstreamFailure, true);
    }

    public Mono<Void> failureOnClaimed(RequestTracker tracker, int status, String errorCode, long inputTokens,
                                       long outputTokens, int toolCalls, Long ttftMs, boolean degraded, boolean hitl,
                                       boolean upstreamFailure) {
        return finalizeRequest(tracker, status, errorCode, false, inputTokens, outputTokens, toolCalls, ttftMs,
                degraded, hitl, upstreamFailure, false);
    }

    private Mono<Void> finalizeRequest(RequestTracker tracker, int status, String errorCode, boolean success,
                                       long inputTokens, long outputTokens, int toolCalls, Long ttftMs,
                                       boolean degraded, boolean hitl, boolean upstreamFailure, boolean claim) {
        if (claim && !tracker.claimFinalization()) {
            log.debug("Request {} already finalized", tracker.getRequestId());
            return Mono.empty();
        }
        AuthContext auth = tracker.getAuth();
        if (auth == null) {
            log.debug("Request {} has no authenticated tenant; usage event skipped", tracker.getRequestId());
            return Mono.empty();
        }
        String tenantId = auth.tenantId();
        long durationMs = tracker.elapsedMillis();
        metrics.recordRequest(tenantId, tracker.getAgentId(), tracker.getModel(), tracker.getRoute(),
                tracker.getMethod(), tracker.getPath(), status, durationMs, errorCode);
        if (!success && upstreamFailure && errorCode != null) {
            metrics.recordUpstreamFailure(tenantId, tracker.getAgentId(), tracker.getModel(), tracker.getRoute(),
                    errorCode);
        }
        if (ttftMs != null) {
            metrics.recordTtft(tenantId, tracker.getAgentId(), tracker.getModel(), tracker.getRoute(), ttftMs);
        }
        metrics.recordTokens(tenantId, tracker.getAgentId(), tracker.getModel(), inputTokens, outputTokens);
        if (tracker.isStreamOpened()) {
            metrics.recordStreamClosed(tenantId);
        }
        publishUsage(tracker, auth, status, success, inputTokens, outputTokens, toolCalls, ttftMs, durationMs,
                errorCode, degraded, hitl);

        Mono<Void> quota = Mono.empty();
        QuotaAdmission admission = tracker.getAdmission();
        if (admission != null) {
            quota = success ? quotaService.settle(admission, inputTokens + outputTokens)
                    : quotaService.release(admission);
        }
        Mono<Void> circuit = Mono.empty();
        if (tracker.isTenantCircuitProbeAllowed()) {
            boolean circuitSuccess = success || !upstreamFailure;
            circuit = circuitBreakerService.recordTenant(auth, circuitSuccess);
        }
        /*
         * Quota/circuit cleanup must not be tied to the response chain. A client
         * can disconnect immediately after the last SSE/WS frame; if cleanup
         * remained an ordinary downstream Mono, Reactor would cancel it midway
         * and leave token reservations and connection slots behind. Schedule
         * the cleanup on its own subscription and complete the caller at once.
         */
        Mono<Void> cleanup = quota.then(circuit);
        cleanup.subscribe(ignored -> {
        }, error -> log.warn("Quota/circuit finalization failed for {}: {}", tracker.getRequestId(),
                error.getMessage()));
        return Mono.empty();
    }

    private void publishUsage(RequestTracker tracker, AuthContext auth, int status, boolean success,
                              long inputTokens, long outputTokens, int toolCalls, Long ttftMs, long durationMs,
                              String errorCode, boolean degraded, boolean hitl) {
        UsageEvent event = new UsageEvent(UUID.randomUUID().toString(), Instant.now(), auth.tenantId(),
                auth.keyId() == null ? "none" : auth.keyId().toString(), tracker.getAgentId(), tracker.getModel(),
                tracker.getRoute(), tracker.getMethod(), tracker.getPath(), status, tracker.isStream(), inputTokens,
                outputTokens, inputTokens + outputTokens, toolCalls, ttftMs, durationMs, tracker.getTraceId(),
                errorCode, degraded, hitl);
        try {
            eventPublisher.publishUsage(event).subscribe(
                    ignored -> { },
                    error -> log.warn("Usage event publication failed for {}: {}", tracker.getRequestId(),
                            error.getMessage()));
        } catch (RuntimeException ex) {
            log.warn("Usage event publication threw for {}: {}", tracker.getRequestId(), ex.getMessage());
        }
    }
}
