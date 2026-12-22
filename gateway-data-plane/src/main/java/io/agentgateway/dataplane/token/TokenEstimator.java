package io.agentgateway.dataplane.token;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentgateway.common.model.AgentRunRequest;
import io.agentgateway.common.model.ChatMessage;
import io.agentgateway.common.model.PolicyConfig;

import java.util.Iterator;
import java.util.Map;

/**
 * Deliberately provider-independent token estimation. It is used only for
 * pre-authorising quota before an LLM response reports real usage; actual usage
 * replaces the estimate whenever the upstream supplies it.
 */
public final class TokenEstimator {

    private TokenEstimator() {
    }

    public static long estimateText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            if (isCjk(codePoint)) {
                tokens += 1.5;
            } else if (!Character.isWhitespace(codePoint)) {
                tokens += 0.25;
            }
        }
        return (long) Math.ceil(tokens);
    }

    public static long estimateAgentInput(AgentRunRequest request) {
        long tokens = estimateText(request.effectiveInput());
        if (request.messages() != null) {
            tokens += request.messages().size() * 4L;
        }
        return tokens + 8;
    }

    public static long estimateLlmInput(JsonNode body) {
        if (body == null) {
            return 0;
        }
        if (body.has("messages") && body.get("messages").isArray()) {
            long tokens = 8;
            for (JsonNode message : body.get("messages")) {
                tokens += 4;
                tokens += estimateText(textAt(message, "role"));
                tokens += estimateText(textAt(message, "content"));
            }
            return tokens;
        }
        if (body.has("prompt")) {
            return estimateText(body.get("prompt").asText()) + 8;
        }
        return estimateText(body.toString()) + 8;
    }

    public static long estimateReservation(long inputEstimate, Integer requestedMaxTokens, PolicyConfig policy) {
        int cap = Math.max(1, policy.getTokenReservationMaxOutput());
        int outputEstimate = requestedMaxTokens != null && requestedMaxTokens > 0
                ? Math.min(requestedMaxTokens, cap) : cap;
        return Math.max(1, inputEstimate) + outputEstimate;
    }

    public static long estimateResponseOutput(JsonNode response) {
        if (response == null) {
            return 0;
        }
        JsonNode choices = response.get("choices");
        if (choices != null && choices.isArray() && !choices.isEmpty()) {
            JsonNode choice = choices.get(0);
            JsonNode message = choice.get("message");
            if (message != null) {
                return estimateText(textAt(message, "content"));
            }
            if (choice.has("delta")) {
                return estimateText(textAt(choice.get("delta"), "content"));
            }
            return estimateText(textAt(choice, "text"));
        }
        for (String field : new String[]{"answer", "output", "content", "text"}) {
            if (response.has(field) && response.get(field).isTextual()) {
                return estimateText(response.get(field).asText());
            }
        }
        return 0;
    }

    public static String textAt(JsonNode node, String field) {
        if (node == null || !node.has(field)) {
            return "";
        }
        JsonNode value = node.get(field);
        if (value.isTextual()) {
            return value.asText();
        }
        if (value.isArray()) {
            StringBuilder builder = new StringBuilder();
            for (JsonNode part : value) {
                if (part.isTextual()) {
                    builder.append(part.asText());
                } else if (part.has("text")) {
                    builder.append(part.get("text").asText());
                } else if (part.has("content")) {
                    builder.append(part.get("content").asText());
                }
            }
            return builder.toString();
        }
        if (value.isObject()) {
            return textAt(value, "content");
        }
        return value.asText("");
    }

    public static long countToolCalls(JsonNode node) {
        if (node == null) {
            return 0;
        }
        if (node.has("tool_calls") && node.get("tool_calls").isArray()) {
            return node.get("tool_calls").size();
        }
        if (node.has("tools_used") && node.get("tools_used").isArray()) {
            return node.get("tools_used").size();
        }
        if (node.has("tool_call") && node.get("tool_call").isObject()) {
            return 1;
        }
        return 0;
    }

    private static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }
}
