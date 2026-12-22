package io.agentgateway.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.FluxExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyExtractors;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@SuppressWarnings({"unchecked", "rawtypes"})
class MockUpstreamsIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @LocalServerPort
    private int port;

    private WebTestClient client;
    private String baseUrl;

    @BeforeEach
    void setUp() {
        baseUrl = "http://localhost:" + port;
        client = WebTestClient.bindToServer()
                .baseUrl(baseUrl)
                .responseTimeout(Duration.ofSeconds(20))
                .build();
    }

    @Test
    void healthAndExposedActuatorEndpointsAreUp() {
        client.get().uri("/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP")
                .jsonPath("$.service").isEqualTo("gateway-mock-upstreams");

        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP");

        client.get().uri("/actuator/info").exchange()
                .expectStatus().isOk();

        client.get().uri("/actuator/env").exchange()
                .expectStatus().isNotFound();
    }

    @Test
    @SuppressWarnings("unchecked")
    void runReturnsAnswerUsageAndToolCalls() {
        String input = "请总结 API 网关的限流策略";
        EntityExchangeResult<Map> result = postJson("/agents/demo-agent/run", runBody("demo-agent", input));

        assertThat(result.getStatus().value()).isEqualTo(200);
        assertThat(result.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("agent");

        Map<String, Object> body = result.getResponseBody();
        assertThat(body)
                .containsEntry("agent_id", "demo-agent")
                .containsEntry("tenant_id", "tenant-acme")
                .containsEntry("trace_id", "trace-run-1")
                .containsEntry("model", "mock-chat-model")
                .containsEntry("degraded", false);
        assertThat((String) body.get("answer")).contains(input);

        Map<String, Object> usage = (Map<String, Object>) body.get("usage");
        assertThat(((Number) usage.get("prompt_tokens")).intValue()).isPositive();
        assertThat(((Number) usage.get("completion_tokens")).intValue()).isPositive();
        assertThat(((Number) usage.get("total_tokens")).intValue())
                .isEqualTo(((Number) usage.get("prompt_tokens")).intValue()
                        + ((Number) usage.get("completion_tokens")).intValue());

        List<Map<String, Object>> toolCalls = (List<Map<String, Object>>) body.get("tool_calls");
        assertThat(toolCalls).hasSize(1);
        assertThat(toolCalls.get(0).get("tool")).isEqualTo("search_knowledge");
        assertThat((Map<String, Object>) toolCalls.get(0).get("arguments"))
                .containsEntry("query", input);
    }

    @Test
    @SuppressWarnings("unchecked")
    void ragFallbackRunIsDegraded() {
        EntityExchangeResult<Map> result = postJson(
                "/agents/rag-fallback/run", runBody("rag-fallback", "What is the refund policy?"));

        assertThat(result.getStatus().value()).isEqualTo(200);
        Map<String, Object> body = result.getResponseBody();
        assertThat(body).containsEntry("agent_id", "rag-fallback")
                .containsEntry("degraded", true);
        assertThat(((String) body.get("answer")).toLowerCase()).contains("degraded fallback");
        assertThat((List<?>) body.get("tool_calls")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void runInjectsAgent5xxFault() {
        EntityExchangeResult<Map> result = postJson(
                "/agents/demo-agent/run",
                runBody("demo-agent", "hello"),
                "X-Mock-Fault", "agent-5xx");

        assertThat(result.getStatus().value()).isEqualTo(503);
        assertThat(result.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("agent");
        Map<String, Object> error = (Map<String, Object>) result.getResponseBody().get("error");
        assertThat(error.get("code")).isEqualTo("MOCK_INJECTED_FAULT");
        assertThat((String) error.get("message")).contains("agent-5xx");
    }

    @Test
    void runAgentSlowOverridesExplicitDelay() {
        long started = System.nanoTime();
        EntityExchangeResult<Map> result = postJson(
                "/agents/demo-agent/run",
                runBody("demo-agent", "slow down"),
                "X-Mock-Fault", "agent-slow",
                "X-Mock-Delay-Ms", "10");
        long elapsedMs = elapsedMillis(started);

        assertThat(result.getStatus().value()).isEqualTo(200);
        assertThat(elapsedMs).isGreaterThanOrEqualTo(900);
    }

    @Test
    void runAgentTimeoutDelaysMoreThanFiveSeconds() {
        long started = System.nanoTime();
        EntityExchangeResult<Map> result = postJson(
                "/agents/demo-agent/run",
                runBody("demo-agent", "timeout"),
                "X-Mock-Fault", "agent-timeout");
        long elapsedMs = elapsedMillis(started);

        assertThat(result.getStatus().value()).isEqualTo(200);
        assertThat(elapsedMs).isGreaterThan(5_000);
    }

    @Test
    void runHonorsExplicitDelayAndIgnoresUnknownFault() {
        long started = System.nanoTime();
        EntityExchangeResult<Map> result = postJson(
                "/agents/demo-agent/run",
                runBody("demo-agent", "delayed"),
                "X-Mock-Fault", "totally-unknown-fault",
                "X-Mock-Delay-Ms", "220");
        long elapsedMs = elapsedMillis(started);

        assertThat(result.getStatus().value()).isEqualTo(200);
        assertThat(elapsedMs).isGreaterThanOrEqualTo(190);
    }

    @Test
    void agentStreamEmitsTokenEventsUsageAndDone() throws Exception {
        String input = "请流式介绍网关";
        List<ServerSentEvent<String>> events = getAgentSseEvents(
                "/agents/demo-agent/stream?input=" + input + "&model=stream-model&max_tokens=64",
                "X-Mock-TTFT-Ms", "0",
                "X-Mock-Chunk-Delay-Ms", "0");

        assertThat(events).hasSizeGreaterThan(2);
        assertThat(events.get(0).event()).isEqualTo("token");

        List<ServerSentEvent<String>> tokenEvents = events.stream()
                .filter(event -> "token".equals(event.event()))
                .toList();
        assertThat(tokenEvents).hasSizeGreaterThan(1);

        String content = tokenEvents.stream()
                .map(ServerSentEvent::data)
                .map(this::parseJson)
                .map(json -> json.get("content").asText())
                .collect(Collectors.joining());
        assertThat(content).contains(input);

        ServerSentEvent<String> usageEvent = events.get(events.size() - 2);
        assertThat(usageEvent.event()).isEqualTo("usage");
        JsonNode usage = parseJson(usageEvent.data());
        assertThat(usage.get("type").asText()).isEqualTo("usage");
        assertPositiveUsage(usage.get("usage"));

        ServerSentEvent<String> doneEvent = events.get(events.size() - 1);
        assertThat(doneEvent.event()).isNull();
        assertThat(doneEvent.data()).isEqualTo("[DONE]");
    }

    @Test
    void agentStreamWireFormatIsRawSse() {
        String raw = rawAgentSse(
                "/agents/demo-agent/stream?input=wire-format",
                "X-Mock-TTFT-Ms", "0",
                "X-Mock-Chunk-Delay-Ms", "0");

        assertThat(raw).contains("event: token\ndata: {\"type\":\"delta\"");
        assertThat(raw).contains("event: usage\ndata: {\"type\":\"usage\"");
        assertThat(raw).endsWith("data: [DONE]\n\n");
        assertThat(raw).doesNotContain("data:event:");
    }

    @Test
    void agentStreamHonorsTtftHeader() {
        long started = System.nanoTime();
        WebTestClient.ResponseSpec response = client.get()
                .uri(uriBuilder -> uriBuilder.path("/agents/demo-agent/stream")
                        .queryParam("input", "slow first token")
                        .queryParam("model", "stream-model")
                        .build())
                .accept(MediaType.TEXT_EVENT_STREAM)
                .header("X-Mock-TTFT-Ms", "500")
                .header("X-Mock-Chunk-Delay-Ms", "0")
                .exchange()
                .expectStatus().isOk();
        ServerSentEvent<String> first = firstSseEvent(response);
        long elapsedMs = elapsedMillis(started);

        assertThat(first.event()).isEqualTo("token");
        assertThat(elapsedMs).isGreaterThanOrEqualTo(400);
    }

    @Test
    void agentStreamErrorSendsTwoDeltasThenError() {
        List<ServerSentEvent<String>> events = getAgentSseEvents(
                "/agents/demo-agent/stream?input=stream%20error%20test&model=stream-model",
                "X-Mock-Fault", "stream-error",
                "X-Mock-TTFT-Ms", "0",
                "X-Mock-Chunk-Delay-Ms", "0");

        List<String> names = events.stream().map(ServerSentEvent::event).toList();
        assertThat(names).containsExactly("token", "token", "error");

        JsonNode error = parseJson(events.get(2).data());
        assertThat(error.get("type").asText()).isEqualTo("error");
    }

    @Test
    void agentStreamInjects5xx() {
        client.get()
                .uri("/agents/demo-agent/stream?input=hello")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .header("X-Mock-Fault", "agent-5xx")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM);
    }

    @Test
    void agentStreamTtftTimeoutKeepsConnectionOpenWithoutEvents() {
        WebClient webClient = WebClient.create(baseUrl);
        Mono<List<String>> body = webClient.get()
                .uri(uriBuilder -> uriBuilder.path("/agents/demo-agent/stream")
                        .queryParam("input", "never first token")
                        .build())
                .accept(MediaType.TEXT_EVENT_STREAM)
                .header("X-Mock-Fault", "stream-ttft-timeout")
                .retrieve()
                .bodyToFlux(String.class)
                .collectList()
                .timeout(Duration.ofMillis(700));

        assertThatThrownBy(() -> body.block(Duration.ofSeconds(3)))
                .hasRootCauseInstanceOf(TimeoutException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void llmNonStreamReturnsOpenAiCompatibleJson() {
        EntityExchangeResult<Map> result = postJson(
                "/llm/chat/completions?provider=primary",
                llmBody(false),
                "X-Mock-Fault", "unknown-llm-fault");

        assertThat(result.getStatus().value()).isEqualTo(200);
        assertThat(result.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("primary");

        Map<String, Object> body = result.getResponseBody();
        assertThat((String) body.get("id")).startsWith("chatcmpl-");
        assertThat(body).containsEntry("object", "chat.completion")
                .containsEntry("model", "gpt-mock-test");
        assertThat(((Number) body.get("created")).longValue()).isPositive();

        Map<String, Object> choice = ((List<Map<String, Object>>) body.get("choices")).get(0);
        assertThat(choice).containsEntry("index", 0).containsEntry("finish_reason", "stop");
        Map<String, Object> message = (Map<String, Object>) choice.get("message");
        assertThat(message).containsEntry("role", "assistant");
        assertThat((String) message.get("content")).contains("API 网关如何做限流");

        Map<String, Object> usage = (Map<String, Object>) body.get("usage");
        int prompt = ((Number) usage.get("prompt_tokens")).intValue();
        int completion = ((Number) usage.get("completion_tokens")).intValue();
        assertThat(prompt).isPositive();
        assertThat(completion).isPositive();
        assertThat(((Number) usage.get("total_tokens")).intValue()).isEqualTo(prompt + completion);
    }

    @Test
    void llmStreamEmitsChunksThenUsageAndDone() throws Exception {
        List<ServerSentEvent<String>> events = postLlmSseEvents(
                "/llm/chat/completions?provider=canary",
                llmBody(true),
                "canary",
                "X-Mock-TTFT-Ms", "0",
                "X-Mock-Chunk-Delay-Ms", "0");

        assertThat(events).hasSizeGreaterThan(2);
        assertThat(events.get(events.size() - 1).data()).isEqualTo("[DONE]");

        List<JsonNode> chunks = new ArrayList<>();
        for (ServerSentEvent<String> event : events.subList(0, events.size() - 1)) {
            chunks.add(JSON.readTree(event.data()));
        }

        String content = chunks.stream()
                .filter(chunk -> chunk.path("choices").size() > 0)
                .map(chunk -> chunk.path("choices").get(0).path("delta").path("content").asText())
                .collect(Collectors.joining());
        assertThat(content).contains("API 网关如何做限流");

        for (JsonNode chunk : chunks) {
            assertThat(chunk.get("object").asText()).isEqualTo("chat.completion.chunk");
            assertThat(chunk.get("model").asText()).isEqualTo("gpt-mock-test");
            assertThat(chunk.get("id").asText()).startsWith("chatcmpl-");
        }
        JsonNode first = chunks.get(0);
        assertThat(first.path("choices").get(0).get("index").asInt()).isZero();
        assertThat(first.path("choices").get(0).get("finish_reason").isNull()).isTrue();

        JsonNode finalChunk = chunks.get(chunks.size() - 1);
        assertThat(finalChunk.path("choices")).isEmpty();
        assertPositiveUsage(finalChunk.get("usage"));
    }

    @Test
    void llmStreamWireFormatIsRawSse() {
        String raw = rawLlmSse(
                "/llm/chat/completions?provider=mini",
                llmBody(true),
                "X-Mock-TTFT-Ms", "0",
                "X-Mock-Chunk-Delay-Ms", "0");

        assertThat(raw).contains("data: {\"id\":\"chatcmpl-");
        assertThat(raw).contains("\"object\":\"chat.completion.chunk\"");
        assertThat(raw).contains("\"finish_reason\":null");
        assertThat(raw).endsWith("data: [DONE]\n\n");
        assertThat(raw.lines().filter(line -> line.startsWith("data: ")).count()).isGreaterThan(2);
    }

    @Test
    void llmFaultsRespectProviderScoping() {
        EntityExchangeResult<Map> globalFault = postJson(
                "/llm/chat/completions?provider=mini",
                llmBody(false),
                "X-Mock-Fault", "llm-5xx");
        assertThat(globalFault.getStatus().value()).isEqualTo(503);
        assertThat(globalFault.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("mini");

        EntityExchangeResult<Map> primaryFault = postJson(
                "/llm/chat/completions?provider=primary",
                llmBody(true),
                "X-Mock-Fault", "llm-primary-5xx");
        assertThat(primaryFault.getStatus().value()).isEqualTo(503);
        assertThat(primaryFault.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("primary");

        EntityExchangeResult<Map> canaryOk = postJson(
                "/llm/chat/completions?provider=canary",
                llmBody(false),
                "X-Mock-Fault", "llm-primary-5xx");
        assertThat(canaryOk.getStatus().value()).isEqualTo(200);
        assertThat(canaryOk.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("canary");

        EntityExchangeResult<Map> streamFault = postJson(
                "/llm/chat/completions?provider=primary",
                llmBody(true),
                "X-Mock-Fault", "llm-5xx");
        assertThat(streamFault.getStatus().value()).isEqualTo(503);
        assertThat(streamFault.getResponseHeaders().getFirst("X-Mock-Provider")).isEqualTo("primary");
    }

    @Test
    void llmStreamHonorsTtftHeader() {
        long started = System.nanoTime();
        WebTestClient.ResponseSpec response = client.post()
                .uri("/llm/chat/completions?provider=mini")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .header("X-Mock-TTFT-Ms", "450")
                .header("X-Mock-Chunk-Delay-Ms", "0")
                .bodyValue(llmBody(true))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Mock-Provider", "mini");
        ServerSentEvent<String> first = firstSseEvent(response);
        long elapsedMs = elapsedMillis(started);

        assertThat(first.data()).contains("chat.completion.chunk");
        assertThat(elapsedMs).isGreaterThanOrEqualTo(350);
    }

    @Test
    @SuppressWarnings("unchecked")
    void toolsReturnToolSpecificMockResults() {
        Map<String, Object> searchArgs = Map.of("query", "refund policy", "top_k", 2);
        EntityExchangeResult<Map> search = postJson("/tools/search_knowledge/call",
                toolBody("search_knowledge", searchArgs, "trace-tool-search"));
        assertThat(search.getStatus().value()).isEqualTo(200);
        Map<String, Object> searchResult = (Map<String, Object>) search.getResponseBody().get("result");
        assertThat(searchResult).containsEntry("query", "refund policy");
        assertThat((List<?>) searchResult.get("results")).isNotEmpty();

        Map<String, Object> weatherArgs = Map.of("city", "Shanghai");
        EntityExchangeResult<Map> weather = postJson("/tools/get_weather/call",
                toolBody("get_weather", weatherArgs, "trace-tool-weather"));
        assertThat(weather.getStatus().value()).isEqualTo(200);
        Map<String, Object> weatherResult = (Map<String, Object>) weather.getResponseBody().get("result");
        assertThat(weatherResult).containsEntry("location", "Shanghai");
        assertThat(((Number) weatherResult.get("temperature_c")).intValue()).isNotZero();

        Map<String, Object> emailArgs = Map.of(
                "to", "user@example.com", "subject", "Demo", "body", "Hello");
        EntityExchangeResult<Map> email = postJson("/tools/send_email/call",
                toolBody("send_email", emailArgs, "trace-tool-email"));
        assertThat(email.getStatus().value()).isEqualTo(200);
        Map<String, Object> emailResult = (Map<String, Object>) email.getResponseBody().get("result");
        assertThat(emailResult).containsEntry("to", "user@example.com")
                .containsEntry("subject", "Demo");
        assertThat((String) emailResult.get("message_id")).isNotBlank();

        Map<String, Object> deleteArgs = Map.of("account_id", "acct-42");
        EntityExchangeResult<Map> delete = postJson("/tools/delete_account/call",
                toolBody("delete_account", deleteArgs, "trace-tool-delete"));
        assertThat(delete.getStatus().value()).isEqualTo(200);
        Map<String, Object> deleteResult = (Map<String, Object>) delete.getResponseBody().get("result");
        assertThat(deleteResult).containsEntry("account_id", "acct-42")
                .containsEntry("status", "deleted");
    }

    @Test
    @SuppressWarnings("unchecked")
    void toolReturnsEchoEnvelopeAnd404ForUnknownTool() {
        Map<String, Object> args = Map.of("query", "hello");
        EntityExchangeResult<Map> ok = postJson("/tools/search_knowledge/call",
                toolBody("search_knowledge", args, "trace-tool-1"));
        assertThat(ok.getStatus().value()).isEqualTo(200);
        assertThat(ok.getResponseBody())
                .containsEntry("tool_name", "search_knowledge")
                .containsEntry("tenant_id", "tenant-acme")
                .containsEntry("agent_id", "demo-agent")
                .containsEntry("trace_id", "trace-tool-1");
        assertThat(ok.getResponseBody().get("result")).isInstanceOf(Map.class);

        EntityExchangeResult<Map> missing = postJson("/tools/not_a_tool/call",
                toolBody("not_a_tool", Map.of(), "trace-tool-missing"));
        assertThat(missing.getStatus().value()).isEqualTo(404);
        Map<String, Object> error = (Map<String, Object>) missing.getResponseBody().get("error");
        assertThat(error).containsEntry("code", "TOOL_NOT_FOUND");
    }

    @Test
    void toolInjects5xxAndTimeoutFaults() {
        EntityExchangeResult<Map> unavailable = postJson("/tools/get_weather/call",
                toolBody("get_weather", Map.of("city", "Paris"), "trace-tool-5xx"),
                "X-Mock-Fault", "tool-5xx");
        assertThat(unavailable.getStatus().value()).isEqualTo(503);

        long started = System.nanoTime();
        EntityExchangeResult<Map> slow = postJson("/tools/get_weather/call",
                toolBody("get_weather", Map.of("city", "Paris"), "trace-tool-timeout"),
                "X-Mock-Fault", "tool-timeout");
        long elapsedMs = elapsedMillis(started);
        assertThat(slow.getStatus().value()).isEqualTo(200);
        assertThat(elapsedMs).isGreaterThan(5_000);
    }

    @Test
    void hitlReviewReturns202PendingReview() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("tenant_id", "tenant-acme");
        request.put("agent_id", "demo-agent");
        request.put("tool_name", "delete_account");
        request.put("arguments", Map.of("account_id", "acct-42"));
        request.put("trace_id", "trace-hitl-1");
        request.put("risk_level", "HIGH");

        EntityExchangeResult<Map> result = postJson("/hitl/review", request);

        assertThat(result.getStatus().value()).isEqualTo(202);
        Map<String, Object> body = result.getResponseBody();
        assertThat(body)
                .containsEntry("status", "PENDING_REVIEW")
                .containsEntry("tool_name", "delete_account")
                .containsEntry("tenant_id", "tenant-acme")
                .containsEntry("trace_id", "trace-hitl-1");
        assertThat((String) body.get("review_id")).startsWith("rev_");
    }

    @Test
    void websocketStreamsDeltaFramesAndUsageForJsonAndPlainText() throws Exception {
        List<String> jsonFrames = wsExchange("{\"input\":\"websocket demo\"}");
        assertWsFrames(jsonFrames, "websocket demo");

        List<String> plainFrames = wsExchange("plain websocket text");
        assertWsFrames(plainFrames, "plain websocket text");
    }

    private void assertWsFrames(List<String> frames, String expectedInput) throws Exception {
        assertThat(frames).hasSizeGreaterThan(1);
        List<String> content = new ArrayList<>();
        boolean sawUsage = false;
        for (String frame : frames) {
            JsonNode json = JSON.readTree(frame);
            if ("delta".equals(json.get("type").asText())) {
                content.add(json.get("content").asText());
            } else if ("usage".equals(json.get("type").asText())) {
                sawUsage = true;
                assertPositiveUsage(json.get("usage"));
            }
        }
        assertThat(String.join("", content)).contains(expectedInput);
        assertThat(sawUsage).isTrue();
    }

    private List<String> wsExchange(String payload) {
        ReactorNettyWebSocketClient wsClient = new ReactorNettyWebSocketClient();
        CopyOnWriteArrayList<String> received = new CopyOnWriteArrayList<>();
        URI uri = URI.create("ws://localhost:" + port + "/agents/ws-demo/ws");

        wsClient.execute(uri, session -> session
                        .send(Mono.just(session.textMessage(payload)))
                        .thenMany(session.receive()
                                .map(WebSocketMessage::getPayloadAsText)
                                .takeUntil(frame -> frame.contains("\"type\":\"usage\"")))
                        .doOnNext(received::add)
                        .then())
                .block(Duration.ofSeconds(6));
        return received;
    }

    private Map<String, Object> runBody(String agentId, String input) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenant_id", "tenant-acme");
        body.put("agent_id", agentId);
        body.put("trace_id", "trace-run-1");
        body.put("input", input);
        body.put("messages", List.of(Map.of("role", "user", "content", input)));
        body.put("model", "mock-chat-model");
        body.put("session_id", "session-1");
        body.put("max_tokens", 128);
        body.put("metadata", Map.of("source", "integration-test"));
        body.put("unknown_field", "ignored");
        return body;
    }

    private Map<String, Object> toolBody(String toolName, Map<String, Object> arguments, String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenant_id", "tenant-acme");
        body.put("agent_id", "demo-agent");
        body.put("tool_name", toolName);
        body.put("arguments", arguments);
        body.put("trace_id", traceId);
        body.put("unknown_field", "ignored");
        return body;
    }

    private Map<String, Object> llmBody(boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", "gpt-mock-test");
        body.put("messages", List.of(
                Map.of("role", "system", "content", "You are a concise assistant."),
                Map.of("role", "user", "content", "API 网关如何做限流？")));
        body.put("stream", stream);
        body.put("max_tokens", 128);
        body.put("temperature", 0.2);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("unknown_field", "ignored");
        return body;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private EntityExchangeResult<Map> postJson(String path, Object body, String... headers) {
        WebTestClient.RequestBodySpec request = client.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON);
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return request.bodyValue(body)
                .exchange()
                .expectBody(Map.class)
                .returnResult();
    }

    private List<ServerSentEvent<String>> getAgentSseEvents(String path, String... headers) {
        WebTestClient.RequestHeadersSpec<?> request = client.get()
                .uri(path)
                .accept(MediaType.TEXT_EVENT_STREAM);
        for (int i = 0; i < headers.length; i += 2) {
            request = request.header(headers[i], headers[i + 1]);
        }
        WebTestClient.ResponseSpec response = request.exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectHeader().valueEquals("X-Mock-Provider", "agent");
        return readSseEvents(response);
    }

    private List<ServerSentEvent<String>> postLlmSseEvents(
            String path, Object body, String provider, String... headers) {
        WebTestClient.RequestBodySpec request = client.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM);
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        WebTestClient.ResponseSpec response = request.bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectHeader().valueEquals("X-Mock-Provider", provider);
        return readSseEvents(response);
    }

    private List<ServerSentEvent<String>> readSseEvents(WebTestClient.ResponseSpec response) {
        FluxExchangeResult<ServerSentEvent<String>> result = response.returnResult(
                new ParameterizedTypeReference<ServerSentEvent<String>>() {
                });
        List<ServerSentEvent<String>> events = result.getResponseBody()
                .collectList()
                .block(Duration.ofSeconds(8));
        return events == null ? List.of() : events;
    }

    private ServerSentEvent<String> firstSseEvent(WebTestClient.ResponseSpec response) {
        FluxExchangeResult<ServerSentEvent<String>> result = response.returnResult(
                new ParameterizedTypeReference<ServerSentEvent<String>>() {
                });
        return result.getResponseBody().next().block(Duration.ofSeconds(3));
    }

    private String rawAgentSse(String path, String... headers) {
        WebClient webClient = WebClient.create(baseUrl);
        WebClient.RequestHeadersSpec<?> request = webClient.get()
                .uri(path)
                .accept(MediaType.TEXT_EVENT_STREAM);
        for (int i = 0; i < headers.length; i += 2) {
            request = request.header(headers[i], headers[i + 1]);
        }
        return rawBody(request);
    }

    private String rawLlmSse(String path, Object body, String... headers) {
        WebClient webClient = WebClient.create(baseUrl);
        WebClient.RequestHeadersSpec<?> request = webClient.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body);
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return rawBody(request);
    }

    private String rawBody(WebClient.RequestHeadersSpec<?> request) {
        List<DataBuffer> buffers = request
                .exchangeToFlux(response -> {
                    if (!response.statusCode().is2xxSuccessful()) {
                        return Flux.error(new AssertionError("Unexpected status: " + response.statusCode()));
                    }
                    return response.body(BodyExtractors.toDataBuffers());
                })
                .collectList()
                .block(Duration.ofSeconds(8));
        if (buffers == null) {
            return "";
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (DataBuffer buffer : buffers) {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            output.write(bytes, 0, bytes.length);
            DataBufferUtils.release(buffer);
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    private JsonNode parseJson(String data) {
        try {
            return JSON.readTree(data);
        } catch (Exception exception) {
            throw new AssertionError("Invalid JSON in SSE data: " + data, exception);
        }
    }

    private void assertPositiveUsage(JsonNode usage) {
        int prompt = usage.get("prompt_tokens").asInt();
        int completion = usage.get("completion_tokens").asInt();
        assertThat(prompt).isPositive();
        assertThat(completion).isPositive();
        assertThat(usage.get("total_tokens").asInt()).isEqualTo(prompt + completion);
    }

    private static long elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
