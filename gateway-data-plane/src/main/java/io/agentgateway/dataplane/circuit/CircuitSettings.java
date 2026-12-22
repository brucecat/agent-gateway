package io.agentgateway.dataplane.circuit;

import io.agentgateway.common.model.PolicyConfig;

public record CircuitSettings(
        boolean enabled,
        int windowSeconds,
        int minRequests,
        double errorRateThreshold,
        int consecutiveFailures,
        int openSeconds,
        int halfOpenProbes
) {

    public static CircuitSettings from(PolicyConfig policy) {
        return new CircuitSettings(policy.isCircuitEnabled(), policy.getCircuitWindowSeconds(),
                policy.getCircuitMinRequests(), policy.getCircuitErrorRateThreshold(),
                policy.getCircuitConsecutiveFailures(), policy.getCircuitOpenSeconds(),
                policy.getCircuitHalfOpenProbes());
    }
}
