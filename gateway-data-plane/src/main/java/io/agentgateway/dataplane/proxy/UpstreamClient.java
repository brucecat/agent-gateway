package io.agentgateway.dataplane.proxy;

import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.netty.channel.ChannelOption;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

@Component
public class UpstreamClient {

    private final DataPlaneProperties properties;
    private final WebClient.Builder baseBuilder;
    private final ConcurrentHashMap<Integer, WebClient> clients = new ConcurrentHashMap<>();

    public UpstreamClient(WebClient.Builder baseBuilder, DataPlaneProperties properties) {
        this.baseBuilder = baseBuilder;
        this.properties = properties;
    }

    public Mono<UpstreamResponse> postJson(String url, Map<String, String> headers, Object body,
                                           int requestTimeoutMs, int connectTimeoutMs) {
        WebClient.RequestBodySpec spec = client(connectTimeoutMs)
                .post()
                .uri(URI.create(url))
                .headers(httpHeaders -> httpHeaders.setAll(headers));
        if (!headers.containsKey("Content-Type")) {
            spec.contentType(MediaType.APPLICATION_JSON);
        }
        return spec.bodyValue(body)
                .exchangeToMono(response -> response.bodyToMono(byte[].class)
                        .defaultIfEmpty(new byte[0])
                        .map(bytes -> new UpstreamResponse(response.statusCode().value(),
                                response.headers().asHttpHeaders(), bytes)))
                .timeout(Duration.ofMillis(Math.max(100, requestTimeoutMs)))
                .onErrorMap(TimeoutException.class, ex -> new UpstreamTimeoutException(
                        "Upstream request timed out after " + requestTimeoutMs + "ms", ex));
    }

    public Mono<UpstreamStream> getStream(String url, Map<String, String> headers, int connectTimeoutMs) {
        return openStream(client(connectTimeoutMs)
                .get()
                .uri(URI.create(url))
                .headers(httpHeaders -> httpHeaders.setAll(headers)));
    }

    public Mono<UpstreamStream> postJsonStream(String url, Map<String, String> headers, Object body,
                                               int connectTimeoutMs) {
        WebClient.RequestBodySpec spec = client(connectTimeoutMs)
                .post()
                .uri(URI.create(url))
                .headers(httpHeaders -> httpHeaders.setAll(headers));
        if (!headers.containsKey("Content-Type")) {
            spec.contentType(MediaType.APPLICATION_JSON);
        }
        return openStream(spec.bodyValue(body));
    }

    private Mono<UpstreamStream> openStream(WebClient.RequestHeadersSpec<?> spec) {
        return spec.retrieve()
                .toEntityFlux(DataBuffer.class)
                .map(entity -> new UpstreamStream(entity.getStatusCode().value(), entity.getHeaders(),
                        entity.getBody() == null ? Flux.empty() : entity.getBody(), null))
                .onErrorResume(WebClientResponseException.class, error -> Mono.just(new UpstreamStream(
                        error.getStatusCode().value(), error.getHeaders(), Flux.empty(),
                        error.getResponseBodyAsByteArray())))
                .onErrorResume(WebClientRequestException.class, error -> Mono.error(error));
    }

    private WebClient client(int connectTimeoutMs) {
        int timeout = Math.max(100, connectTimeoutMs);
        return clients.computeIfAbsent(timeout, key -> {
            HttpClient httpClient = HttpClient.create()
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, key)
                    .compress(false);
            int maxBytes = (int) Math.min(Integer.MAX_VALUE, Math.max(262_144L, properties.getProxy().getMaxParseBytes()));
            return baseBuilder.clone()
                    .clientConnector(new ReactorClientHttpConnector(httpClient))
                    .exchangeStrategies(ExchangeStrategies.builder()
                            .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(maxBytes))
                            .build())
                    .build();
        });
    }
}
