package io.agentgateway.controlplane.support;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.Map;

@Getter
public class ControlPlaneException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Integer retryAfterSeconds;
    private final Map<String, Object> details;

    public ControlPlaneException(HttpStatus status, String code, String message) {
        this(status, code, message, null, Map.of());
    }

    public ControlPlaneException(HttpStatus status, String code, String message, Map<String, Object> details) {
        this(status, code, message, null, details);
    }

    public ControlPlaneException(HttpStatus status, String code, String message, Integer retryAfterSeconds,
                                 Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
        this.details = details == null ? Map.of() : details;
    }

    public static ControlPlaneException notFound(String code, String message) {
        return new ControlPlaneException(HttpStatus.NOT_FOUND, code, message);
    }

    public static ControlPlaneException conflict(String code, String message) {
        return new ControlPlaneException(HttpStatus.CONFLICT, code, message);
    }

    public static ControlPlaneException badRequest(String code, String message) {
        return new ControlPlaneException(HttpStatus.BAD_REQUEST, code, message);
    }
}
