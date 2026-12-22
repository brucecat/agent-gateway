package io.agentgateway.mock.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.mock.api.dto.AssistantMessage;
import io.agentgateway.mock.api.dto.ChatCompletionChoice;
import io.agentgateway.mock.api.dto.ChatCompletionChunk;
import io.agentgateway.mock.api.dto.ChatCompletionResponse;
import io.agentgateway.mock.api.dto.ChunkChoice;
import io.agentgateway.mock.api.dto.ChunkDelta;
import io.agentgateway.mock.api.dto.LlmChatRequest;
import io.agentgateway.mock.api.dto.MockErrorResponse;
import io.agentgateway.mock.service.LlmCompletion;
import io.agentgateway.mock.service.LlmService;
import io.agentgateway.mock.support.MockFaultPolicy;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@RestController
public class LlmController {

    private static final MediaType SSE_UTF8 =
            new MediaType("text", "event-stream", StandardCharsets.UTF_8);

    private final LlmService llmService;
    private final MockFaultPolicy faultPolicy;
    private final ObjectMapper objectMapper;

    public LlmController(LlmService llmService, MockFaultPolicy faultPolicy, ObjectMapper objectMapper) {
        this.llmService = llmService;
        this.faultPolicy = faultPolicy;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/llm/chat/completions")
    public Mono<Void> chatCompletions(
            @RequestParam(name = "provider", required = false) String providerParam,
            @RequestHeader HttpHeaders headers,
            @RequestBody LlmChatRequest request,
            ServerWebExchange exchange) {

        String provider = normalizeProvider(providerParam);
        ServerHttpResponse response = exchange.getResponse();
        response.getHeaders().set("X-Mock-Provider", provider);

        Set<String> faults = faultPolicy.faults(headers);
        if (faultPolicy.llmShouldFail(faults, provider)) {
            String failure = faultPolicy.llmFailureToken(faults, provider);
            return writeJson(response, HttpStatus.SERVICE_UNAVAILABLE,
                    MockErrorResponse.of("MOCK_INJECTED_FAULT", "Injected fault: " + failure, null));
        }

        boolean stream = Boolean.TRUE.equals(request.stream());
        LlmCompletion completion = llmService.complete(request, provider);
        long initialDelayMs = faultPolicy.llmInitialDelayMs(headers, faults, provider, stream);
        long chunkDelayMs = faultPolicy.llmChunkDelayMs(headers);

        if (stream) {
            response.setStatusCode(HttpStatus.OK);
            response.getHeaders().setContentType(SSE_UTF8);
            response.getHeaders().setCacheControl("no-cache");
            response.getHeaders().set("X-Accel-Buffering", "no");

            Flux<Mono<DataBuffer>> body = streamEvents(completion, initialDelayMs, chunkDelayMs)
                    .map(event -> Mono.just(response.bufferFactory()
                            .wrap(event.getBytes(StandardCharsets.UTF_8))));
            return response.writeAndFlushWith(body);
        }

        Mono<Void> write = Mono.defer(() -> writeJson(
                response, HttpStatus.OK, completionResponse(completion)));
        return initialDelayMs > 0
                ? Mono.delay(Duration.ofMillis(initialDelayMs)).then(write)
                : write;
    }

    private ChatCompletionResponse completionResponse(LlmCompletion completion) {
        return new ChatCompletionResponse(
                completion.id(),
                "chat.completion",
                completion.created(),
                completion.model(),
                List.of(new ChatCompletionChoice(
                        0,
                        new AssistantMessage("assistant", completion.content()),
                        "stop")),
                completion.usage());
    }

    private Flux<String> streamEvents(LlmCompletion completion, long initialDelayMs, long chunkDelayMs) {
        List<String> chunks = llmService.chunks(completion.content());
        if (chunks.isEmpty()) {
            chunks = List.of("");
        }

        List<DelayedEvent> events = new ArrayList<>();
        for (int index = 0; index < chunks.size(); index++) {
            long delay = index == 0 ? initialDelayMs : chunkDelayMs;
            ChatCompletionChunk chunk = new ChatCompletionChunk(
                    completion.id(),
                    "chat.completion.chunk",
                    completion.created(),
                    completion.model(),
                    List.of(new ChunkChoice(0, new ChunkDelta(chunks.get(index)), null)),
                    null);
            events.add(new DelayedEvent(delay, dataLine(chunk)));
        }
        ChatCompletionChunk usageChunk = new ChatCompletionChunk(
                completion.id(),
                "chat.completion.chunk",
                completion.created(),
                completion.model(),
                List.of(),
                completion.usage());
        events.add(new DelayedEvent(0, dataLine(usageChunk)));
        events.add(new DelayedEvent(0, "data: [DONE]\n\n"));

        return Flux.fromIterable(events)
                .concatMap(event -> event.delayMs() > 0
                        ? Mono.delay(Duration.ofMillis(event.delayMs())).thenReturn(event.payload())
                        : Mono.just(event.payload()));
    }

    private Mono<Void> writeJson(ServerHttpResponse response, HttpStatus status, Object payload) {
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(payload);
        } catch (JsonProcessingException exception) {
            return Mono.error(new IllegalStateException("Unable to serialize JSON response", exception));
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    private String dataLine(Object payload) {
        try {
            return "data: " + objectMapper.writeValueAsString(payload) + "\n\n";
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize LLM stream event", exception);
        }
    }

    private String normalizeProvider(String provider) {
        if (provider == null || provider.isBlank()) {
            return "primary";
        }
        return provider.trim().toLowerCase(Locale.ROOT);
    }

    private record DelayedEvent(long delayMs, String payload) {
    }
}
