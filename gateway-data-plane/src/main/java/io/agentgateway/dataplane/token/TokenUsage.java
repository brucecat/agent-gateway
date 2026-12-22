package io.agentgateway.dataplane.token;

public record TokenUsage(
        long inputTokens,
        long outputTokens
) {

    public long totalTokens() {
        return inputTokens + outputTokens;
    }
}
