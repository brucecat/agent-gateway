package io.agentgateway.common.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AgentRunRequest(
        @NotBlank @Size(max = 100) String agentId,
        @Size(max = 1_000_000) String input,
        List<ChatMessage> messages,
        @Size(max = 100) String model,
        @Size(max = 100) String sessionId,
        Map<String, Object> metadata,
        Integer maxTokens
) {

    public boolean hasPrompt() {
        return (input != null && !input.isBlank()) || (messages != null && !messages.isEmpty());
    }

    public String effectiveInput() {
        if (input != null && !input.isBlank()) {
            return input;
        }
        if (messages == null || messages.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (ChatMessage message : messages) {
            if (message != null) {
                if (message.role() != null) {
                    builder.append(message.role()).append(": ");
                }
                if (message.content() != null) {
                    builder.append(message.content());
                }
                builder.append('\n');
            }
        }
        return builder.toString();
    }
}
