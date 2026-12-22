package io.agentgateway.dataplane.circuit;

public record CircuitDecision(boolean allowed, String state, long retryAfterMs) {

    public static CircuitDecision allowed(String state) {
        return new CircuitDecision(true, state, 0);
    }
}
