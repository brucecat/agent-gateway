package io.agentgateway.dataplane.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.proxy.LlmService;
import io.agentgateway.dataplane.support.GatewayException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Map;

@RestController
@RequestMapping("/v1/llm")
@RequiredArgsConstructor
public class LlmController {

    private final LlmService llmService;

    @PostMapping(value = "/chat/completions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Void> chat(@RequestBody JsonNode body, ServerWebExchange exchange) {
        if (body == null || !body.isObject()) {
            return Mono.error(new GatewayException(HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT,
                    "Request body must be a JSON object"));
        }
        if (body.path("stream").asBoolean(false)) {
            return llmService.stream(exchange, body);
        }
        return llmService.chat(exchange, body).flatMap(entity -> {
            ServerHttpResponse response = exchange.getResponse();
            response.setStatusCode(entity.getStatusCode());
            for (Map.Entry<String, java.util.List<String>> header : entity.getHeaders().entrySet()) {
                response.getHeaders().put(header.getKey(), new java.util.ArrayList<>(header.getValue()));
            }
            byte[] bytes = entity.getBody();
            if (bytes == null || bytes.length == 0) {
                return response.setComplete();
            }
            DataBuffer buffer = response.bufferFactory().wrap(bytes);
            return response.writeWith(Mono.just(buffer));
        });
    }
}
