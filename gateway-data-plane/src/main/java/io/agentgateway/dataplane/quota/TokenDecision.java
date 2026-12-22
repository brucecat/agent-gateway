package io.agentgateway.dataplane.quota;

public record TokenDecision(boolean allowed, long used, long reserved, long reservedAmount) {
}
