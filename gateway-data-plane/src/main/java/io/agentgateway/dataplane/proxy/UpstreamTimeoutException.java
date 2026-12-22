package io.agentgateway.dataplane.proxy;

public class UpstreamTimeoutException extends RuntimeException {

    public UpstreamTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
