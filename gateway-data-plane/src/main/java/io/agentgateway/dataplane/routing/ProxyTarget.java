package io.agentgateway.dataplane.routing;

public record ProxyTarget(
        String url,
        String circuitKey,
        String label,
        boolean fallback,
        String modelName
) {
}
