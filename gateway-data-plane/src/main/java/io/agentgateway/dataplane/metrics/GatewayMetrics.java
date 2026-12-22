package io.agentgateway.dataplane.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class GatewayMetrics {

    private final MeterRegistry registry;
    private final ConcurrentHashMap<String, AtomicInteger> activeStreams = new ConcurrentHashMap<>();
    private final AtomicLong configVersion = new AtomicLong();
    private final AtomicInteger spoolFiles = new AtomicInteger();

    public GatewayMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("agent_gateway_config_version", configVersion, AtomicLong::get).register(registry);
        Gauge.builder("agent_gateway_event_spool_files", spoolFiles, AtomicInteger::get)
                .tag("transport", "spool")
                .register(registry);
    }

    public void recordRequest(String tenantId, String agentId, String model, String route, String method, String path,
                              int status, long durationMs, String errorCode) {
        String[] tags = {
                "tenant_id", safe(tenantId), "agent_id", safe(agentId), "model", safe(model),
                "route", safe(route), "method", safe(method), "path", safe(path),
                "status", Integer.toString(status), "error_code", safe(errorCode)
        };
        registry.counter("agent_gateway_requests_total", tags).increment();
        Timer.builder("agent_gateway_request_duration_seconds")
                .tags(tags)
                .register(registry)
                .record(Duration.ofMillis(Math.max(0, durationMs)));
    }

    public void recordTtft(String tenantId, String agentId, String model, String route, long ttftMs) {
        Timer.builder("agent_gateway_ttft_seconds")
                .tags("tenant_id", safe(tenantId), "agent_id", safe(agentId), "model", safe(model),
                        "route", safe(route))
                .register(registry)
                .record(Duration.ofMillis(Math.max(0, ttftMs)));
    }

    public void recordTokens(String tenantId, String agentId, String model, long inputTokens, long outputTokens) {
        if (inputTokens > 0) {
            registry.counter("agent_gateway_tokens_total", "tenant_id", safe(tenantId), "agent_id", safe(agentId),
                    "model", safe(model), "direction", "input").increment(inputTokens);
        }
        if (outputTokens > 0) {
            registry.counter("agent_gateway_tokens_total", "tenant_id", safe(tenantId), "agent_id", safe(agentId),
                    "model", safe(model), "direction", "output").increment(outputTokens);
        }
    }

    public void recordRateLimited(String tenantId, String dimension) {
        registry.counter("agent_gateway_rate_limited_total", "tenant_id", safe(tenantId), "dimension", safe(dimension))
                .increment();
    }

    public void recordQuotaExhausted(String tenantId, String dimension) {
        registry.counter("agent_gateway_quota_exhausted_total", "tenant_id", safe(tenantId),
                "dimension", safe(dimension)).increment();
    }

    public void recordCircuitOpen(String tenantId, String scope) {
        registry.counter("agent_gateway_circuit_open_total", "tenant_id", safe(tenantId), "scope", safe(scope))
                .increment();
    }

    public void recordCircuitStateChange(String tenantId, String scope, String state) {
        registry.counter("agent_gateway_circuit_state_changes_total", "tenant_id", safe(tenantId),
                "scope", safe(scope), "state", safe(state)).increment();
    }

    public void recordToolCall(String tenantId, String agentId, String tool, String status) {
        registry.counter("agent_gateway_tool_calls_total", "tenant_id", safe(tenantId), "agent_id", safe(agentId),
                "tool", safe(tool), "status", safe(status)).increment();
    }

    public void recordStreamOpened(String tenantId) {
        activeCounter(tenantId).incrementAndGet();
        registry.counter("agent_gateway_sse_connections_opened_total", "tenant_id", safe(tenantId)).increment();
    }

    public void recordStreamClosed(String tenantId) {
        AtomicInteger counter = activeCounter(tenantId);
        counter.updateAndGet(value -> Math.max(0, value - 1));
        registry.counter("agent_gateway_sse_connections_closed_total", "tenant_id", safe(tenantId)).increment();
    }

    public void recordUpstreamFailure(String tenantId, String agentId, String model, String route, String code) {
        registry.counter("agent_gateway_upstream_failures_total", "tenant_id", safe(tenantId),
                "agent_id", safe(agentId), "model", safe(model), "route", safe(route), "code", safe(code)).increment();
    }

    public void recordStoreFallback(String store) {
        registry.counter("agent_gateway_store_fallbacks_total", "store", safe(store)).increment();
    }

    public void recordEventFailure(String transport) {
        registry.counter("agent_gateway_event_publish_failures_total", "transport", safe(transport)).increment();
    }

    public void recordSpoolSize(int size) {
        spoolFiles.set(size);
    }

    public void recordQueueWait(String tenantId, long milliseconds) {
        registry.counter("agent_gateway_rate_limit_queue_total", "tenant_id", safe(tenantId)).increment();
        Timer.builder("agent_gateway_rate_limit_queue_wait_seconds")
                .tag("tenant_id", safe(tenantId))
                .register(registry)
                .record(Duration.ofMillis(Math.max(0, milliseconds)));
    }

    public void recordConfigRefresh(boolean success, long version) {
        registry.counter("agent_gateway_config_refresh_total", "result", success ? "success" : "failure").increment();
        configVersion.set(version);
    }

    public Counter counter(String name, String... tags) {
        return registry.counter(name, tags);
    }

    private AtomicInteger activeCounter(String tenantId) {
        return activeStreams.computeIfAbsent(safe(tenantId), key -> {
            AtomicInteger value = new AtomicInteger();
            Gauge.builder("agent_gateway_sse_connections_active", value, AtomicInteger::get)
                    .tag("tenant_id", key)
                    .register(registry);
            return value;
        });
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "none" : value;
    }
}
