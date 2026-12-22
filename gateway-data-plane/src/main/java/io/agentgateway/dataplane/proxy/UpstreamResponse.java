package io.agentgateway.dataplane.proxy;

import org.springframework.http.HttpHeaders;

public record UpstreamResponse(
        int status,
        HttpHeaders headers,
        byte[] body
) {

    public boolean successful() {
        return status >= 200 && status < 300;
    }
}
