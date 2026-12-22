package io.agentgateway.dataplane.quota;

public record RateLimitDecision(boolean allowed, long remaining, long retryAfterMs) {
}
