package io.agentgateway.dataplane.proxy;

import io.agentgateway.dataplane.routing.ProxyTarget;
import io.agentgateway.dataplane.support.GatewayException;

public record ProxyExecution(
        ProxyTarget target,
        UpstreamResponse response,
        GatewayException error,
        boolean degraded,
        int attempts
) {

    public boolean hasResponse() {
        return response != null;
    }

    public boolean successful() {
        return response != null && response.successful();
    }
}
