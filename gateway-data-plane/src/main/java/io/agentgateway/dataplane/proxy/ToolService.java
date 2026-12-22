package io.agentgateway.dataplane.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.model.RiskLevel;
import io.agentgateway.common.model.ToolCallRequest;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.auth.AuthService;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.events.EventPublisher;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.policy.PermissionService;
import io.agentgateway.dataplane.quota.QuotaService;
import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.routing.RouteResolver;
import io.agentgateway.dataplane.support.GatewayErrors;
import io.agentgateway.dataplane.support.GatewayException;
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

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

@Slf4j
@Service
@RequiredArgsConstructor
public class ToolService {

    private final AuthService authService;
    private final PermissionService permissionService;
    private final RouteResolver routeResolver;
    private final QuotaService quotaService;
    private final CircuitBreakerService circuitBreakerService;
    private final ProxyExecutor proxyExecutor;
    private final UpstreamClient upstreamClient;
    private final UpstreamHeaderFactory headerFactory;
    private final UsageService usageService;
    private final EventPublisher eventPublisher;
    private final GatewayMetrics metrics;
    private final DataPlaneProperties properties;
    private final ObjectMapper objectMapper;

    public Mono<ResponseEntity<byte[]>> call(ServerWebExchange exchange, ToolCallRequest request) {
        RequestTracker tracker = new RequestTracker(exchange);
        Mono<ResponseEntity<byte[]>> flow = authService.authenticate(exchange)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    tracker.setAgentId(request.agentId());
                    tracker.setModel("none");
                    permissionService.requireAgent(auth, request.agentId());
                    permissionService.requireTool(auth, request.agentId(), request.toolName());
                    var toolRoute = routeResolver.requireToolRoute(request.toolName());
                    ProxyTarget toolTarget = routeResolver.resolveTool(request.toolName());
                    boolean hitl = auth.policy().isHitlEnabled()
                            && toolRoute.riskLevel().atLeast(RiskLevel.valueOf(auth.policy().getHitlRiskThreshold()));
                    ProxyTarget target = hitl
                            ? new ProxyTarget(properties.getHitl().getReviewUrl(),
                            "tool:" + request.toolName() + ":hitl", "tool:" + request.toolName() + ":hitl",
                            false, null)
                            : toolTarget;
                    tracker.setHitl(hitl);
                    tracker.setRoute(target.label());
                    return quotaService.admit(auth, tracker.getRequestId(), 0, false, true, false)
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
                                            Map<String, Object> body = toolBody(request, auth, tracker, toolRoute.riskLevel(),
                                                    hitl);
                                            Function<ProxyTarget, Mono<UpstreamResponse>> sender = ignored -> {
                                                Map<String, String> headers = headerFactory.headers(exchange, auth, tracker,
                                                        MediaType.APPLICATION_JSON_VALUE);
                                                headers.put("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                                                return upstreamClient.postJson(target.url(), headers, body,
                                                        auth.policy().getRequestTimeoutMs(),
                                                        auth.policy().getConnectTimeoutMs());
                                            };
                                            return proxyExecutor.execute(List.of(target), auth, "tool", sender)
                                                    .flatMap(execution -> handleExecution(execution, tracker, auth,
                                                            request, toolRoute.riskLevel(), hitl));
                                        });
                            });
                });
        return flow
                .doOnError(error -> {
                    GatewayException gatewayError = GatewayErrors.normalize(error);
                    metrics.recordToolCall(tracker.getAuth() == null ? "anonymous" : tracker.getAuth().tenantId(),
                            request.agentId(), request.toolName(),
                            Integer.toString(gatewayError.getStatus().value()));
                })
                .onErrorResume(error -> finalizeError(tracker, error, request));
    }

    private Mono<ResponseEntity<byte[]>> handleExecution(ProxyExecution execution, RequestTracker tracker,
                                                         AuthContext auth, ToolCallRequest request,
                                                         RiskLevel riskLevel, boolean hitl) {
        if (execution.target() != null) {
            tracker.setRoute(execution.target().label());
        }
        tracker.setDegraded(execution.degraded());
        UpstreamResponse response = execution.response();
        if (response == null) {
            return Mono.error(execution.error() == null
                    ? new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "Tool upstream request failed")
                    : execution.error());
        }
        if (response.successful()) {
            return usageService.success(tracker, response.status(), 0, 0, 1, null, false, hitl)
                    .thenReturn(buildResponse(execution, hitl))
                    .doOnSuccess(ignored -> {
                        metrics.recordToolCall(auth.tenantId(), request.agentId(), request.toolName(),
                                Integer.toString(response.status()));
                        if (riskLevel.atLeast(RiskLevel.HIGH) || hitl) {
                            publishAudit(auth, request, riskLevel, hitl, response.status(), tracker);
                        }
                    });
        }
        if (response.status() >= 400 && response.status() < 500) {
            GatewayException error = new GatewayException(HttpStatus.valueOf(response.status()),
                    GatewayErrorCodes.UPSTREAM_ERROR, "Tool upstream returned HTTP " + response.status());
            return usageService.failure(tracker, response.status(), error.getCode(), 0, 0, 1, null, false, hitl,
                            false)
                    .then(Mono.error(error));
        }
        return Mono.error(new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                "Tool upstream returned HTTP " + response.status()));
    }

    private Mono<ResponseEntity<byte[]>> finalizeError(RequestTracker tracker, Throwable error,
                                                       ToolCallRequest request) {
        GatewayException gatewayError = GatewayErrors.normalize(error);
        return usageService.failure(tracker, gatewayError.getStatus().value(), gatewayError.getCode(), 0, 0, 1,
                        null, tracker.isDegraded(), tracker.isHitl(), GatewayErrors.isUpstreamFailure(gatewayError))
                .then(Mono.error(gatewayError));
    }

    private ResponseEntity<byte[]> buildResponse(ProxyExecution execution, boolean hitl) {
        UpstreamResponse response = execution.response();
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        MediaType contentType = response.headers().getContentType();
        if (contentType != null) {
            builder.contentType(contentType);
        }
        if (execution.target() != null) {
            builder.header("X-Gateway-Route", execution.target().label());
        }
        if (hitl) {
            builder.header("X-Gateway-HITL", "true");
        }
        return builder.body(response.body());
    }

    private Map<String, Object> toolBody(ToolCallRequest request, AuthContext auth, RequestTracker tracker,
                                         RiskLevel riskLevel, boolean hitl) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenant_id", auth.tenantId());
        body.put("agent_id", request.agentId());
        body.put("tool_name", request.toolName());
        body.put("arguments", request.arguments());
        body.put("trace_id", tracker.getTraceId());
        body.put("risk_level", riskLevel.name());
        if (hitl) {
            body.put("hitl", true);
        }
        return body;
    }

    private void publishAudit(AuthContext auth, ToolCallRequest request, RiskLevel riskLevel, boolean hitl,
                              int status, RequestTracker tracker) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("agent_id", request.agentId());
        detail.put("tool_name", request.toolName());
        detail.put("risk_level", riskLevel.name());
        detail.put("hitl", hitl);
        detail.put("status", status);
        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(detail);
        } catch (Exception ex) {
            serialized = detail.toString();
        }
        AuditEvent event = new AuditEvent(UUID.randomUUID().toString(), Instant.now(), auth.tenantId(),
                "agent:" + request.agentId(), hitl ? "TOOL_HITL" : "TOOL_CALL", "tool", request.toolName(),
                serialized, tracker.getTraceId(), riskLevel.name());
        try {
            eventPublisher.publishAudit(event).subscribe(ignored -> { },
                    error -> log.warn("Audit event publication failed: {}", error.getMessage()));
        } catch (RuntimeException ex) {
            log.warn("Audit event publication threw: {}", ex.getMessage());
        }
    }
}
