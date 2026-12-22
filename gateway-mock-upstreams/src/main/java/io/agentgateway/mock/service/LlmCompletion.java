package io.agentgateway.mock.service;

import io.agentgateway.mock.api.dto.TokenUsage;

public record LlmCompletion(
        String id,
        long created,
        String model,
        String content,
        TokenUsage usage
) {
}
