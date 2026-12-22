package io.agentgateway.dataplane.proxy;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import reactor.core.publisher.Flux;

public record UpstreamStream(
        int status,
        HttpHeaders headers,
        Flux<DataBuffer> body,
        byte[] errorBody
) {

    public boolean successful() {
        return status >= 200 && status < 300;
    }
}
