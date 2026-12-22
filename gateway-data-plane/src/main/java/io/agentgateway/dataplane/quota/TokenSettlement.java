package io.agentgateway.dataplane.quota;

public record TokenSettlement(long used, long reserved) {
}
