package io.agentgateway.dataplane.quota;

public record DailyDecision(boolean allowed, long used) {
}
