package io.agentgateway.dataplane.token;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;

@Component
public class UsageExtractor {

    private final ObjectMapper objectMapper;

    public UsageExtractor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Finds a usage object nested under usage/token_usage/tokens (or at the root)
     * and reads both snake_case and camelCase counters. Returns null when no
     * usage counters are present.
     */
    public TokenUsage extract(JsonNode root) {
        if (root == null) {
            return null;
        }
        Deque<JsonNode> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < 200) {
            JsonNode node = queue.poll();
            if (node == null || !node.isContainerNode()) {
                continue;
            }
            TokenUsage direct = usageFromObject(node);
            if (direct != null) {
                return direct;
            }
            node.fields().forEachRemaining(entry -> {
                JsonNode child = entry.getValue();
                if (child.isContainerNode()) {
                    queue.add(child);
                }
            });
        }
        return null;
    }

    public TokenUsage extractFromText(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return extract(objectMapper.readTree(text));
        } catch (Exception ex) {
            return null;
        }
    }

    private TokenUsage usageFromObject(JsonNode node) {
        Long input = firstNumber(node, "prompt_tokens", "input_tokens", "promptTokens", "inputTokens");
        Long output = firstNumber(node, "completion_tokens", "output_tokens", "completionTokens", "outputTokens");
        Long total = firstNumber(node, "total_tokens", "totalTokens");
        boolean hasUsage = node.has("usage") || node.has("token_usage") || node.has("usage_metadata");
        if (input == null && output == null && total == null) {
            return null;
        }
        if (input == null && output == null && total != null) {
            input = total;
            output = 0L;
        }
        return new TokenUsage(input == null ? 0 : input, output == null ? 0 : output);
    }

    private static Long firstNumber(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && value.isNumber()) {
                return value.asLong();
            }
            if (value != null && value.isTextual()) {
                try {
                    return Long.parseLong(value.asText());
                } catch (NumberFormatException ignored) {
                    // Ignore non-numeric strings.
                }
            }
        }
        return null;
    }
}
