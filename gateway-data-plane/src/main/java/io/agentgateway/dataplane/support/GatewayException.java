package io.agentgateway.dataplane.support;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.Map;

@Getter
public class GatewayException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Integer retryAfterSeconds;
    private final Map<String, Object> details;

    public GatewayException(HttpStatus status, String code, String message) {
        this(status, code, message, null, Map.of());
    }

    public GatewayException(HttpStatus status, String code, String message, Integer retryAfterSeconds) {
        this(status, code, message, retryAfterSeconds, Map.of());
    }

    public GatewayException(HttpStatus status, String code, String message, Map<String, Object> details) {
        this(status, code, message, null, details);
    }

    public GatewayException(HttpStatus status, String code, String message, Integer retryAfterSeconds,
                            Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
        this.details = details == null ? Map.of() : details;
    }
}
