package io.agentgateway.dataplane.proxy;

import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.usage.RequestTracker;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the trusted identity/trace headers forwarded to Agent, Tool and LLM
 * services. Client credentials are never forwarded. X-Mock-* headers are only
 * copied in local demo mode so fault injection cannot be triggered in production.
 */
@Component
@RequiredArgsConstructor
public class UpstreamHeaderFactory {

    private final DataPlaneProperties properties;

    public Map<String, String> headers(ServerWebExchange exchange, AuthContext auth, RequestTracker tracker,
                                       String accept) {
        return headers(exchange.getRequest().getHeaders(), auth, tracker, accept);
    }

    public Map<String, String> headers(HttpHeaders clientHeaders, AuthContext auth, RequestTracker tracker,
                                       String accept) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HttpHeaders.ACCEPT, accept);
        headers.put("X-Tenant-Id", auth.tenantId());
        headers.put("X-Trace-Id", tracker.getTraceId());
        if (tracker.getTraceParent() != null) {
            headers.put("traceparent", tracker.getTraceParent());
        }
        headers.put("X-Request-Id", tracker.getRequestId());
        if (!"none".equals(tracker.getAgentId())) {
            headers.put("X-Agent-Id", tracker.getAgentId());
        }
        if (!"none".equals(tracker.getModel())) {
            headers.put("X-Model-Name", tracker.getModel());
        }
        if (properties.getDemo().isAllowMockHeaders()) {
            clientHeaders.forEach((name, values) -> {
                if (name.toLowerCase(Locale.ROOT).startsWith("x-mock-")) {
                    headers.put(name, String.join(",", values));
                }
            });
        }
        return headers;
    }
}
