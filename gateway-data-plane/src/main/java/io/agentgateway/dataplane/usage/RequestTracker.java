package io.agentgateway.dataplane.usage;

import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.quota.QuotaAdmission;
import io.agentgateway.dataplane.support.GatewayAttributes;
import lombok.Getter;
import lombok.Setter;
import org.springframework.web.server.ServerWebExchange;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-request mutable bookkeeping shared by the proxy orchestrators and the
 * usage finalizer. Finalization is claimed exactly once. A tracker without an
 * exchange is used for WebSocket connections, where only identity, timing and
 * accounting context are available.
 */
@Getter
public class RequestTracker {

    private final ServerWebExchange exchange;
    private final String traceId;
    private final String traceParent;
    private final String requestId;
    private final long startNanos;
    private final String method;
    private final String path;
    private final AtomicBoolean finalized = new AtomicBoolean(false);

    @Setter
    private AuthContext auth;
    @Setter
    private String agentId = "none";
    @Setter
    private String model = "none";
    @Setter
    private String route = "none";
    @Setter
    private boolean stream;
    @Setter
    private QuotaAdmission admission;
    @Setter
    private boolean tenantCircuitProbeAllowed;
    @Setter
    private boolean streamOpened;
    @Setter
    private boolean degraded;
    @Setter
    private boolean hitl;

    public RequestTracker(ServerWebExchange exchange) {
        this(exchange.getAttribute(GatewayAttributes.TRACE_ID),
                exchange.getAttribute(GatewayAttributes.TRACE_PARENT),
                exchange.getAttribute(GatewayAttributes.REQUEST_ID),
                exchange.getAttribute(GatewayAttributes.START_NANOS),
                exchange.getRequest().getMethod() == null ? "UNKNOWN" : exchange.getRequest().getMethod().name(),
                exchange.getRequest().getPath().value(), exchange);
    }

    public RequestTracker(String traceId, String traceParent, String requestId, Long startNanos, String method,
                          String path) {
        this(traceId, traceParent, requestId, startNanos, method, path, null);
    }

    private RequestTracker(String traceId, String traceParent, String requestId, Long startNanos, String method,
                           String path, ServerWebExchange exchange) {
        this.exchange = exchange;
        this.traceId = traceId == null ? UUID.randomUUID().toString().replace("-", "") : traceId;
        this.traceParent = traceParent;
        this.requestId = requestId == null ? UUID.randomUUID().toString() : requestId;
        this.startNanos = startNanos == null ? System.nanoTime() : startNanos;
        this.method = method;
        this.path = path;
    }

    public boolean claimFinalization() {
        return finalized.compareAndSet(false, true);
    }

    public boolean isFinalized() {
        return finalized.get();
    }

    public long elapsedMillis() {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
