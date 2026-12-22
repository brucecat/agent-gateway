package io.agentgateway.dataplane.config;

import io.agentgateway.common.model.AuthIntrospection;
import io.agentgateway.common.model.AuthIntrospectionRequest;
import io.agentgateway.common.model.GatewaySnapshot;
import io.netty.channel.ChannelOption;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

@Component
public class ControlPlaneClient {

    private final DataPlaneProperties properties;
    private final WebClient webClient;

    public ControlPlaneClient(WebClient.Builder webClientBuilder, DataPlaneProperties properties) {
        this.properties = properties;
        String base = properties.getConfig().getControlPlaneUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        long connectTimeout = Math.max(500, properties.getConfig().getRequestTimeoutMs());
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) connectTimeout)
                .responseTimeout(Duration.ofMillis(properties.getConfig().getRequestTimeoutMs()))
                .compress(false);
        this.webClient = webClientBuilder.clone()
                .baseUrl(base)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .defaultHeader("X-Internal-Token", properties.getInternalToken())
                .exchangeStrategies(ExchangeStrategies.builder()
                        .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(16 * 1024 * 1024))
                        .build())
                .build();
    }

    public Mono<GatewaySnapshot> fetchSnapshot() {
        return webClient.get()
                .uri("/internal/v1/config/current")
                .retrieve()
                .bodyToMono(GatewaySnapshot.class)
                .timeout(Duration.ofMillis(properties.getConfig().getRequestTimeoutMs()));
    }

    public Mono<AuthIntrospection> introspect(String accessKey) {
        return webClient.post()
                .uri("/internal/v1/auth/introspect")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new AuthIntrospectionRequest(accessKey))
                .retrieve()
                .bodyToMono(AuthIntrospection.class)
                .timeout(Duration.ofMillis(properties.getAuth().getRequestTimeoutMs()));
    }
}
