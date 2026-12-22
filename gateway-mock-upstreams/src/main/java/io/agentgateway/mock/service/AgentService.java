package io.agentgateway.mock.service;

import io.agentgateway.mock.api.dto.AgentRunRequest;
import io.agentgateway.mock.api.dto.AgentRunResponse;
import io.agentgateway.mock.api.dto.MockChatMessage;
import io.agentgateway.mock.api.dto.TokenUsage;
import io.agentgateway.mock.api.dto.ToolCall;
import io.agentgateway.mock.support.MockIds;
import io.agentgateway.mock.support.TextChunker;
import io.agentgateway.mock.support.TokenEstimator;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AgentService {

    public static final String RAG_FALLBACK_AGENT = "rag-fallback";
    public static final String SEARCH_TOOL = "search_knowledge";

    private static final int MAX_ECHO_CODE_POINTS = 300;
    private static final int STREAM_CHUNK_CODE_POINTS = 10;

    public AgentRunResponse run(String agentId, AgentRunRequest request) {
        String effectiveInput = effectiveInput(request);
        boolean degraded = RAG_FALLBACK_AGENT.equalsIgnoreCase(agentId);
        String answer = answerFor(agentId, effectiveInput);

        String tenantId = valueOrDefault(request.tenantId(), "unknown");
        String traceId = valueOrDefault(request.traceId(), MockIds.newTraceId());
        String model = valueOrDefault(request.model(), "mock-agent-model");
        TokenUsage usage = TokenEstimator.usage(effectiveInput, answer);

        List<ToolCall> toolCalls = degraded
                ? List.of()
                : List.of(new ToolCall(SEARCH_TOOL, searchArguments(effectiveInput)));
        return new AgentRunResponse(
                agentId,
                tenantId,
                traceId,
                model,
                answer,
                usage,
                toolCalls,
                degraded);
    }

    public String answerFor(String agentId, String rawInput) {
        String query = rawInput == null || rawInput.isBlank()
                ? "No input provided."
                : rawInput.strip();
        String preview = TextChunker.truncate(query, MAX_ECHO_CODE_POINTS);

        if (RAG_FALLBACK_AGENT.equalsIgnoreCase(agentId)) {
            return "Degraded fallback: RAG retrieval is unavailable, so this is a basic answer "
                    + "without knowledge-base context. Received input: \"" + preview + "\"";
        }
        return "Mock agent '" + agentId + "' received: \"" + preview + "\". "
                + "This is a simulated answer produced by gateway-mock-upstreams for local demos "
                + "and end-to-end tests.";
    }

    public List<String> chunks(String answer) {
        return TextChunker.chunk(answer, STREAM_CHUNK_CODE_POINTS);
    }

    private Map<String, Object> searchArguments(String input) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", input == null || input.isBlank() ? "No input provided." : input.strip());
        arguments.put("top_k", 3);
        return arguments;
    }

    private String effectiveInput(AgentRunRequest request) {
        if (request.input() != null && !request.input().isBlank()) {
            return request.input();
        }
        if (request.messages() != null) {
            for (int index = request.messages().size() - 1; index >= 0; index--) {
                MockChatMessage message = request.messages().get(index);
                if (message != null && message.content() != null && !message.content().isBlank()) {
                    return message.content();
                }
            }
        }
        return "";
    }

    private String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
