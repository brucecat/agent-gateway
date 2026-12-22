package io.agentgateway.dataplane.token;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Passively inspects SSE bytes while they are being proxied. It never changes or
 * delays the bytes sent to the client. Only complete lines are parsed; the
 * re-buffered tail is bounded by the proxy's parse budget.
 */
public class SseUsageAccumulator {

    private final ObjectMapper objectMapper;
    private final UsageExtractor usageExtractor;
    private final int maxBufferBytes;
    private final ByteArrayOutputStream lineBuffer = new ByteArrayOutputStream(512);
    private final StringBuilder content = new StringBuilder();
    private TokenUsage usage;
    private long toolCalls;
    private long rawBytes;
    private boolean sawAnyEvent;
    private String eventType;
    private String errorCode;
    private String errorMessage;

    public SseUsageAccumulator(ObjectMapper objectMapper, UsageExtractor usageExtractor, int maxBufferBytes) {
        this.objectMapper = objectMapper;
        this.usageExtractor = usageExtractor;
        this.maxBufferBytes = Math.max(16_384, maxBufferBytes);
    }

    public synchronized void accept(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        rawBytes = Math.min(maxBufferBytes, rawBytes + bytes.length);
        for (byte value : bytes) {
            if (value == '\n') {
                processLine();
            } else if (lineBuffer.size() < maxBufferBytes) {
                lineBuffer.write(value);
            }
        }
    }

    public synchronized StreamResult finish() {
        if (lineBuffer.size() > 0) {
            processLine();
        }
        TokenUsage parsed = usage;
        long outputEstimate = TokenEstimator.estimateText(content.toString());
        if (outputEstimate == 0 && rawBytes > 0) {
            // Some providers only send metadata or unrecognized deltas. Estimate
            // from raw bytes as a conservative fallback for accounting.
            outputEstimate = Math.max(1, rawBytes / 4);
        }
        return new StreamResult(parsed, outputEstimate, toolCalls, parsed != null, sawAnyEvent, errorCode,
                errorMessage);
    }

    private void processLine() {
        String line = lineBuffer.toString(StandardCharsets.UTF_8).strip();
        lineBuffer.reset();
        if (line.isEmpty()) {
            if ("error".equalsIgnoreCase(eventType) && errorCode == null) {
                errorCode = "STREAM_ERROR";
                errorMessage = "Upstream reported a stream error";
            }
            eventType = null;
            return;
        }
        if (line.startsWith("event:")) {
            eventType = line.substring("event:".length()).trim();
            return;
        }
        if (!line.startsWith("data:")) {
            return;
        }
        String payload = line.substring("data:".length()).trim();
        if (payload.isEmpty() || "[DONE]".equals(payload)) {
            return;
        }
        sawAnyEvent = true;
        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (Exception ex) {
            if ("error".equalsIgnoreCase(eventType) && errorCode == null) {
                errorCode = "STREAM_ERROR";
                errorMessage = payload.length() > 500 ? payload.substring(0, 500) : payload;
            }
            return;
        }
        if (root != null) {
            markError(root);
        }
        TokenUsage found = usageExtractor.extract(root);
        if (found != null) {
            usage = found;
        }
        String delta = deltaText(root);
        if (!delta.isEmpty() && content.length() < maxBufferBytes) {
            content.append(delta);
        }
        long tools = TokenEstimator.countToolCalls(root);
        if (tools > toolCalls) {
            toolCalls = tools;
        }
    }

    private void markError(JsonNode root) {
        JsonNode error = root.get("error");
        boolean errorType = root.has("type") && root.get("type").isTextual()
                && root.get("type").asText().toLowerCase(Locale.ROOT).contains("error");
        if (error == null && !errorType && !"error".equalsIgnoreCase(eventType)) {
            return;
        }
        if (errorCode == null) {
            String code = null;
            String message = null;
            if (error != null && error.isObject()) {
                code = text(error, "code");
                message = text(error, "message");
            } else if (error != null && error.isTextual()) {
                message = error.asText();
            }
            if (code == null) {
                code = text(root, "code");
            }
            if (message == null) {
                message = text(root, "message");
            }
            errorCode = code == null || code.isBlank() ? "STREAM_ERROR" : code;
            errorMessage = message == null || message.isBlank() ? "Upstream reported a stream error" : message;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static String deltaText(JsonNode root) {
        JsonNode choices = root.get("choices");
        if (choices != null && choices.isArray() && !choices.isEmpty()) {
            JsonNode delta = choices.get(0).get("delta");
            if (delta != null) {
                return TokenEstimator.textAt(delta, "content");
            }
        }
        if (root.has("type") && root.get("type").asText().toLowerCase(Locale.ROOT).contains("delta")) {
            return TokenEstimator.textAt(root, "content");
        }
        if (root.has("delta") && root.get("delta").isTextual()) {
            return root.get("delta").asText();
        }
        if (root.has("content") && root.get("content").isTextual()) {
            return root.get("content").asText();
        }
        return "";
    }

    public record StreamResult(
            TokenUsage usage,
            long estimatedOutputTokens,
            long toolCalls,
            boolean foundUsage,
            boolean sawAnyEvent,
            String errorCode,
            String errorMessage
    ) {
    }
}
