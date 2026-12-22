package io.agentgateway.dataplane.quota;

public record UsageCounters(long requests, long usedTokens, long reservedTokens, int activeConnections) {
}
