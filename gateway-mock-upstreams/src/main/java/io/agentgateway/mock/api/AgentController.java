package io.agentgateway.mock.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.mock.api.dto.AgentRunRequest;
import io.agentgateway.mock.api.dto.AgentRunResponse;
import io.agentgateway.mock.api.dto.StreamDeltaEvent;
import io.agentgateway.mock.api.dto.StreamErrorEvent;
import io.agentgateway.mock.api.dto.StreamUsageEvent;
import io.agentgateway.mock.api.dto.TokenUsage;
import io.agentgateway.mock.service.AgentService;
import io.agentgateway.mock.support.MockFaultPolicy;
import io.agentgateway.mock.support.MockHttpException;
import io.agentgateway.mock.support.TokenEstimator;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
import java.util.Set;

@RestController
public class AgentController {

    private static final MediaType SSE_UTF8 =
            new MediaType("text", "event-stream", StandardCharsets.UTF_8);

    private final AgentService agentService;
    private final MockFaultPolicy faultPolicy;
    private final ObjectMapper objectMapper;

    public AgentController(AgentService agentService, MockFaultPolicy faultPolicy, ObjectMapper objectMapper) {
        this.agentService = agentService;
        this.faultPolicy = faultPolicy;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/agents/{agentId}/run")
    public Mono<ResponseEntity<AgentRunResponse>> run(
            @PathVariable String agentId,
            @RequestBody AgentRunRequest request,
            @RequestHeader HttpHeaders headers) {

        Set<String> faults = faultPolicy.faults(headers);
        if (faultPolicy.agentShouldFail(faults)) {
            return Mono.error(new MockHttpException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "MOCK_INJECTED_FAULT",
                    "Injected fault: " + MockFaultPolicy.AGENT_5XX,
                    "agent",
                    request.traceId()));
        }

        long delayMs = faultPolicy.agentRunDelayMs(headers, faults);
        Mono<AgentRunResponse> response = Mono.fromSupplier(() -> agentService.run(agentId, request));
        if (delayMs > 0) {
            response = response.delayElement(Duration.ofMillis(delayMs));
        }
        return response.map(body -> ResponseEntity.ok()
                .header("X-Mock-Provider", "agent")
                .body(body));
    }

    @GetMapping(value = "/agents/{agentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Mono<Void> stream(
            @PathVariable String agentId,
            @RequestParam(name = "input", required = false) String input,
            @RequestParam(name = "model", required = false) String model,
            @RequestParam(name = "max_tokens", required = false) Integer maxTokens,
            @RequestHeader HttpHeaders headers,
            ServerWebExchange exchange) {

        ServerHttpResponse response = exchange.getResponse();
        Set<String> faults = faultPolicy.faults(headers);
        if (faultPolicy.agentShouldFail(faults)) {
            String error = sse("error", new StreamErrorEvent(
                    "error", "AGENT_UNAVAILABLE", "Injected fault: " + MockFaultPolicy.AGENT_5XX));
            return writeSse(response, HttpStatus.SERVICE_UNAVAILABLE, Flux.just(error));
        }

        String query = input == null ? "" : input;
        String answer = agentService.answerFor(agentId, query);
        TokenUsage usage = TokenEstimator.usage(query, answer);

        if (faults.contains(MockFaultPolicy.STREAM_TTFT_TIMEOUT)) {
            // Keep the exchange open without emitting any event; it only ends
            // when the client disconnects.
            return writeSse(response, HttpStatus.OK, Flux.never());
        }

        List<String> chunks = agentService.chunks(answer);
        long firstTokenDelayMs = faultPolicy.agentStreamTtftMs(headers);
        long chunkDelayMs = faultPolicy.agentStreamChunkDelayMs(headers);
        boolean streamError = faults.contains(MockFaultPolicy.STREAM_ERROR);

        List<DelayedEvent> events = new ArrayList<>();
        int deltaCount = streamError ? Math.min(2, chunks.size()) : chunks.size();
        for (int index = 0; index < deltaCount; index++) {
            long delay = index == 0 ? firstTokenDelayMs : chunkDelayMs;
            events.add(new DelayedEvent(delay,
                    sse("token", new StreamDeltaEvent("delta", chunks.get(index)))));
        }

        if (streamError) {
            events.add(new DelayedEvent(0, sse("error", new StreamErrorEvent(
                    "error", "STREAM_ERROR", "Injected mock stream error"))));
        } else {
            events.add(new DelayedEvent(0, sse("usage", new StreamUsageEvent("usage", usage))));
            events.add(new DelayedEvent(0, "data: [DONE]\n\n"));
        }

        Flux<String> body = Flux.fromIterable(events)
                .concatMap(event -> delayed(event.delayMs(), event.payload()));
        return writeSse(response, HttpStatus.OK, body);
    }

    private Mono<Void> writeSse(ServerHttpResponse response, HttpStatus status, Flux<String> events) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(SSE_UTF8);
        response.getHeaders().setCacheControl("no-cache");
        response.getHeaders().set("X-Accel-Buffering", "no");
        response.getHeaders().set("X-Mock-Provider", "agent");
        Flux<Mono<DataBuffer>> body = events.map(event -> Mono.just(response.bufferFactory()
                .wrap(event.getBytes(StandardCharsets.UTF_8))));
        return response.writeAndFlushWith(body);
    }

    private Mono<String> delayed(long delayMs, String payload) {
        if (delayMs <= 0) {
            return Mono.just(payload);
        }
        return Mono.delay(Duration.ofMillis(delayMs)).thenReturn(payload);
    }

    private String sse(String eventName, Object payload) {
        try {
            return "event: " + eventName + "\ndata: " + objectMapper.writeValueAsString(payload) + "\n\n";
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize SSE payload", exception);
        }
    }

    private record DelayedEvent(long delayMs, String payload) {
    }
}
