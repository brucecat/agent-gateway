package io.agentgateway.dataplane.quota;

public record ConnectionDecision(boolean allowed, int active) {
}
