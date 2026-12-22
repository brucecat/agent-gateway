package io.agentgateway.dataplane.support;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.api.ErrorDetail;
import io.agentgateway.common.api.ErrorEnvelope;
import io.micrometer.core.instrument.util.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@RestControllerAdvice
public class GatewayExceptionHandler {

    @ExceptionHandler(GatewayException.class)
    public ResponseEntity<ErrorEnvelope> handleGateway(GatewayException ex, ServerWebExchange exchange) {
        return build(exchange, ex.getStatus(), ex.getCode(), ex.getMessage(), ex.getRetryAfterSeconds(),
                ex.getDetails());
    }

    @ExceptionHandler(WebExchangeBindException.class)
    public ResponseEntity<ErrorEnvelope> handleValidation(WebExchangeBindException ex, ServerWebExchange exchange) {
        Map<String, Object> details = new LinkedHashMap<>();
        ex.getFieldErrors().forEach(error -> details.put(error.getField(), error.getDefaultMessage()));
        return build(exchange, HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT, "Request validation failed", null,
                details);
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<ErrorEnvelope> handleInput(ServerWebInputException ex, ServerWebExchange exchange) {
        if (ex.getCause() instanceof DataBufferLimitException || ex.getStatusCode().value() == 413) {
            return build(exchange, HttpStatus.PAYLOAD_TOO_LARGE, GatewayErrorCodes.PAYLOAD_TOO_LARGE,
                    "Request body is too large or cannot be decoded", null, Map.of());
        }
        return build(exchange, HttpStatus.BAD_REQUEST, GatewayErrorCodes.INVALID_INPUT, "Malformed request body", null,
                Map.of());
    }

    @ExceptionHandler({DataBufferLimitException.class})
    public ResponseEntity<ErrorEnvelope> handleTooLarge(DataBufferLimitException ex, ServerWebExchange exchange) {
        return build(exchange, HttpStatus.PAYLOAD_TOO_LARGE, GatewayErrorCodes.PAYLOAD_TOO_LARGE,
                "Request body is too large", null, Map.of());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorEnvelope> handleResponseStatus(ResponseStatusException ex, ServerWebExchange exchange) {
        String message = ex.getReason() == null ? "Request failed" : ex.getReason();
        return build(exchange, HttpStatus.valueOf(ex.getStatusCode().value()), GatewayErrorCodes.INVALID_INPUT, message,
                null, Map.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorEnvelope> handleUnexpected(Exception ex, ServerWebExchange exchange) {
        log.error("Unhandled data-plane error", ex);
        return build(exchange, HttpStatus.INTERNAL_SERVER_ERROR, GatewayErrorCodes.INTERNAL_ERROR,
                "Unexpected gateway error", null, Map.of());
    }

    private ResponseEntity<ErrorEnvelope> build(ServerWebExchange exchange, HttpStatus status, String code,
                                                String message, Integer retryAfter, Map<String, Object> details) {
        String traceId = exchange.getAttribute(GatewayAttributes.TRACE_ID);
        ErrorDetail detail = new ErrorDetail(code, message, traceId == null ? "unknown" : traceId, retryAfter,
                details == null ? Map.of() : details);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (retryAfter != null) {
            builder.header(HttpHeaders.RETRY_AFTER, Integer.toString(Math.max(0, retryAfter)));
        }
        return builder.body(new ErrorEnvelope(detail));
    }
}
