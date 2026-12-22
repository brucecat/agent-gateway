package io.agentgateway.dataplane.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.api.ErrorEnvelope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class ErrorResponseWriter {

    private final ObjectMapper objectMapper;

    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String code, String message,
                            Integer retryAfterSeconds, Map<String, Object> details) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();
        }
        String traceId = exchange.getAttribute(GatewayAttributes.TRACE_ID);
        ErrorEnvelope body = new ErrorEnvelope(new io.agentgateway.common.api.ErrorDetail(code, message,
                traceId == null ? "unknown" : traceId, retryAfterSeconds, details == null ? Map.of() : details));
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException ex) {
            log.error("Cannot serialize gateway error", ex);
            bytes = "{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"Cannot serialize error\"}}"
                    .getBytes(StandardCharsets.UTF_8);
        }
        response.setStatusCode(status);
        HttpHeaders headers = response.getHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentLength(bytes.length);
        headers.setCacheControl("no-store");
        if (retryAfterSeconds != null) {
            headers.set(HttpHeaders.RETRY_AFTER, Integer.toString(Math.max(0, retryAfterSeconds)));
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }
}
