package io.agentgateway.mock.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentgateway.mock.api.dto.LlmChatRequest;
import io.agentgateway.mock.api.dto.TokenUsage;
import io.agentgateway.mock.support.MockIds;
import io.agentgateway.mock.support.TextChunker;
import io.agentgateway.mock.support.TokenEstimator;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class LlmService {

    private static final int MAX_PROMPT_ECHO_CODE_POINTS = 500;
    private static final int STREAM_CHUNK_CODE_POINTS = 16;

    public LlmCompletion complete(LlmChatRequest request, String provider) {
        String model = request.model() == null || request.model().isBlank()
                ? "mock-" + provider + "-model"
                : request.model();

        PromptContent prompt = readMessages(request.messages());
        String question;
        if (!prompt.lastUserContent().isBlank()) {
            question = prompt.lastUserContent();
        } else if (!prompt.lastAnyContent().isBlank()) {
            question = prompt.lastAnyContent();
        } else {
            question = "No message content was provided.";
        }
        String preview = TextChunker.truncate(question.strip(), MAX_PROMPT_ECHO_CODE_POINTS);
        String content = "Mock " + provider + " reply: " + preview
                + " This simulated completion is generated from the supplied messages.";

        String promptText = prompt.fullPrompt().isBlank() ? question : prompt.fullPrompt();
        TokenUsage usage = TokenEstimator.usage(promptText, content);
        String id = MockIds.newId("chatcmpl-");
        return new LlmCompletion(id, Instant.now().getEpochSecond(), model, content, usage);
    }

    public List<String> chunks(String content) {
        return TextChunker.chunk(content, STREAM_CHUNK_CODE_POINTS);
    }

    private PromptContent readMessages(JsonNode messages) {
        if (messages == null || !messages.isArray()) {
            return new PromptContent("", "", "");
        }
        StringBuilder fullPrompt = new StringBuilder();
        String lastUserContent = "";
        String lastAnyContent = "";

        for (JsonNode message : messages) {
            if (message == null || !message.isObject()) {
                continue;
            }
            String role = message.path("role").isTextual() ? message.get("role").asText() : "user";
            String content = contentText(message.get("content"));
            if (content.isBlank()) {
                continue;
            }
            fullPrompt.append(role).append(": ").append(content).append('\n');
            lastAnyContent = content;
            if ("user".equalsIgnoreCase(role)) {
                lastUserContent = content;
            }
        }
        return new PromptContent(fullPrompt.toString(), lastUserContent, lastAnyContent);
    }

    private String contentText(JsonNode content) {
        if (content == null || content.isNull() || content.isMissingNode()) {
            return "";
        }
        if (content.isTextual()) {
            return content.asText();
        }
        if (content.isArray()) {
            StringBuilder builder = new StringBuilder();
            for (JsonNode part : content) {
                String text = contentText(part);
                if (!text.isBlank()) {
                    if (!builder.isEmpty()) {
                        builder.append('\n');
                    }
                    builder.append(text);
                }
            }
            return builder.toString();
        }
        if (content.isObject()) {
            if (content.has("text")) {
                return contentText(content.get("text"));
            }
            if (content.has("content")) {
                return contentText(content.get("content"));
            }
            return "";
        }
        return content.isValueNode() ? content.asText() : "";
    }

    private record PromptContent(
            String fullPrompt,
            String lastUserContent,
            String lastAnyContent
    ) {
    }
}
