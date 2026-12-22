package io.agentgateway.dataplane.token;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Passive accumulator for text frames relayed over a WebSocket. Frames are
 * forwarded unchanged to the client; this only extracts usage counters and
 * content for fallback estimation.
 */
public class WebSocketUsageAccumulator {

    private final ObjectMapper objectMapper;
    private final UsageExtractor usageExtractor;
    private final StringBuilder content = new StringBuilder();
    private TokenUsage usage;
    private long toolCalls;
    private long frames;
    private long rawChars;

    public WebSocketUsageAccumulator(ObjectMapper objectMapper, UsageExtractor usageExtractor) {
        this.objectMapper = objectMapper;
        this.usageExtractor = usageExtractor;
    }

    public synchronized void accept(String text) {
        if (text == null) {
            return;
        }
        frames++;
        rawChars += text.length();
        JsonNode root;
        try {
            root = objectMapper.readTree(text);
        } catch (Exception ex) {
            return;
        }
        if (root == null) {
            return;
        }
        TokenUsage found = usageExtractor.extract(root);
        if (found != null) {
            usage = found;
        }
        String delta = deltaText(root);
        if (!delta.isEmpty() && content.length() < 1_000_000) {
            content.append(delta);
        }
        long tools = TokenEstimator.countToolCalls(root);
        if (tools > toolCalls) {
            toolCalls = tools;
        }
    }

    public synchronized Result finish() {
        long estimated = TokenEstimator.estimateText(content.toString());
        if (estimated == 0 && rawChars > 0) {
            estimated = Math.max(1, rawChars / 4);
        }
        return new Result(usage, estimated, toolCalls, frames, usage != null);
    }

    private static String deltaText(JsonNode root) {
        JsonNode choices = root.get("choices");
        if (choices != null && choices.isArray() && !choices.isEmpty()) {
            JsonNode delta = choices.get(0).get("delta");
            if (delta != null) {
                return TokenEstimator.textAt(delta, "content");
            }
        }
        if (root.has("type") && root.get("type").asText().toLowerCase().contains("delta")) {
            return TokenEstimator.textAt(root, "content");
        }
        if (root.has("delta") && root.get("delta").isTextual()) {
            return root.get("delta").asText();
        }
        if (root.has("content") && root.get("content").isTextual()) {
            return root.get("content").asText();
        }
        if (root.has("answer") && root.get("answer").isTextual()) {
            return root.get("answer").asText();
        }
        return "";
    }

    public record Result(TokenUsage usage, long estimatedOutputTokens, long toolCalls, long frames,
                         boolean foundUsage) {
    }
}
