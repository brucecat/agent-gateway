package io.agentgateway.dataplane.proxy;

import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.support.GatewayException;

public record StreamExecution(
        ProxyTarget target,
        UpstreamStream stream,
        GatewayException error,
        boolean degraded,
        boolean outcomePending,
        int attempts
) {
}
