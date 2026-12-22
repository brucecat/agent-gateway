package io.agentgateway.mock.support;

import org.springframework.http.HttpStatus;

public class MockHttpException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String provider;
    private final String traceId;

    public MockHttpException(HttpStatus status, String code, String message, String provider, String traceId) {
        super(message);
        this.status = status;
        this.code = code;
        this.provider = provider;
        this.traceId = traceId;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public String getProvider() {
        return provider;
    }

    public String getTraceId() {
        return traceId;
    }
}
