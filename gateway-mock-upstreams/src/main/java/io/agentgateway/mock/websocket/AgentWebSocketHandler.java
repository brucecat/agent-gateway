package io.agentgateway.mock.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.mock.api.dto.StreamDeltaEvent;
import io.agentgateway.mock.api.dto.StreamUsageEvent;
import io.agentgateway.mock.api.dto.TokenUsage;
import io.agentgateway.mock.service.AgentService;
import io.agentgateway.mock.support.TextChunker;
import io.agentgateway.mock.support.TokenEstimator;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

@Component
public class AgentWebSocketHandler implements WebSocketHandler {

    private static final int STREAM_CHUNK_CODE_POINTS = 12;

    private final AgentService agentService;
    private final ObjectMapper objectMapper;

    public AgentWebSocketHandler(AgentService agentService, ObjectMapper objectMapper) {
        this.agentService = agentService;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> handle(WebSocketSession session) {
        Flux<WebSocketMessage> replies = session.receive()
                .filter(message -> message.getType() == WebSocketMessage.Type.TEXT)
                .map(WebSocketMessage::getPayloadAsText)
                .concatMap(payload -> Flux.fromIterable(framesFor(payload))
                        .map(session::textMessage));
        return session.send(replies);
    }

    private List<String> framesFor(String payload) {
        String input = extractInput(payload);
        String answer = agentService.answerFor("ws-agent", input);
        TokenUsage usage = TokenEstimator.usage(input, answer);

        List<String> chunks = TextChunker.chunk(answer, STREAM_CHUNK_CODE_POINTS);
        if (chunks.isEmpty()) {
            chunks = List.of("");
        }
        List<String> frames = new ArrayList<>();
        for (String chunk : chunks) {
            frames.add(toJson(new StreamDeltaEvent("delta", chunk)));
        }
        frames.add(toJson(new StreamUsageEvent("usage", usage)));
        return frames;
    }

    private String extractInput(String payload) {
        if (payload == null) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(payload);
            if (node == null) {
                return payload;
            }
            if (node.isTextual()) {
                return node.asText();
            }
            if (node.isObject()) {
                JsonNode input = node.get("input");
                if (input != null && input.isValueNode() && !input.asText().isBlank()) {
                    return input.asText();
                }
                JsonNode messages = node.get("messages");
                if (messages != null && messages.isArray()) {
                    for (int index = messages.size() - 1; index >= 0; index--) {
                        JsonNode content = messages.get(index).get("content");
                        if (content != null && content.isTextual() && !content.asText().isBlank()) {
                            return content.asText();
                        }
                    }
                }
                // Any other JSON object is still a valid request; answer against its raw form.
                return payload;
            }
            if (node.isValueNode()) {
                return node.asText();
            }
        } catch (JsonProcessingException ignored) {
            // Non-JSON text frames are accepted as raw input.
        }
        return payload;
    }

    private String toJson(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize WebSocket frame", exception);
        }
    }
}
