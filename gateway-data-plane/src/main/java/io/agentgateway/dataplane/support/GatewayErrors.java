package io.agentgateway.dataplane.support;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.proxy.UpstreamTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.WebClientRequestException;

import java.util.concurrent.TimeoutException;

public final class GatewayErrors {

    private GatewayErrors() {
    }

    public static GatewayException normalize(Throwable error) {
        if (error instanceof GatewayException gatewayException) {
            return gatewayException;
        }
        if (error instanceof UpstreamTimeoutException || error instanceof TimeoutException) {
            return new GatewayException(HttpStatus.GATEWAY_TIMEOUT, GatewayErrorCodes.UPSTREAM_TIMEOUT,
                    "Upstream timed out");
        }
        if (error instanceof WebClientRequestException) {
            return new GatewayException(HttpStatus.BAD_GATEWAY, GatewayErrorCodes.UPSTREAM_ERROR,
                    "Could not reach upstream");
        }
        return new GatewayException(HttpStatus.INTERNAL_SERVER_ERROR, GatewayErrorCodes.INTERNAL_ERROR,
                "Unexpected gateway error");
    }

    public static boolean isUpstreamFailure(GatewayException error) {
        String code = error.getCode();
        return GatewayErrorCodes.UPSTREAM_ERROR.equals(code)
                || GatewayErrorCodes.UPSTREAM_TIMEOUT.equals(code)
                || GatewayErrorCodes.FIRST_TOKEN_TIMEOUT.equals(code)
                || GatewayErrorCodes.CIRCUIT_OPEN.equals(code)
                || GatewayErrorCodes.TENANT_CIRCUIT_OPEN.equals(code);
    }
}
