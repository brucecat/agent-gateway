package io.agentgateway.dataplane.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.netty.channel.ChannelOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.client.HttpClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Usage/audit transport with at-least-once delivery intent:
 * Kafka or HTTP ingest first; failures are written as JSON spool files and
 * replayed by a scheduler. The data-plane request path never waits for a
 * database write or for a recovered event broker.
 */
@Slf4j
@Component
public class SpoolingEventPublisher implements EventPublisher {

    private final DataPlaneProperties properties;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final WebClient httpClient;
    private final GatewayMetrics metrics;
    private final AtomicBoolean replaying = new AtomicBoolean(false);

    public SpoolingEventPublisher(DataPlaneProperties properties, ObjectMapper objectMapper,
                                  ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider,
                                  GatewayMetrics metrics) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.kafkaTemplate = kafkaTemplateProvider.getIfAvailable();
        this.metrics = metrics;
        String base = properties.getEvents().getHttpBaseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        HttpClient client = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) properties.getEvents().getHttpTimeoutMs())
                .responseTimeout(Duration.ofMillis(properties.getEvents().getHttpTimeoutMs()));
        this.httpClient = WebClient.builder()
                .baseUrl(base)
                .clientConnector(new ReactorClientHttpConnector(client))
                .defaultHeader("X-Internal-Token", properties.getInternalToken())
                .build();
    }

    @Override
    public Mono<Void> publishUsage(UsageEvent event) {
        return publish("usage", event.tenantId(), event);
    }

    @Override
    public Mono<Void> publishAudit(AuditEvent event) {
        return publish("audit", event.tenantId(), event);
    }

    private Mono<Void> publish(String kind, String key, Object event) {
        return Mono.fromCallable(() -> objectMapper.writeValueAsString(event))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(payload -> deliver(kind, key, payload)
                        .onErrorResume(error -> spool(kind, key, payload, error)));
    }

    private Mono<Void> deliver(String kind, String key, String payload) {
        if ("kafka".equalsIgnoreCase(properties.getEvents().getMode())) {
            if (kafkaTemplate == null) {
                return Mono.error(new IllegalStateException("Kafka event mode is enabled but no KafkaTemplate is available"));
            }
            String topic = "usage".equals(kind) ? properties.getEvents().getUsageTopic()
                    : properties.getEvents().getAuditTopic();
            return Mono.fromFuture(kafkaTemplate.send(topic, key == null ? "unknown" : key, payload)).then();
        }
        return httpClient.post()
                .uri("/internal/v1/events/" + kind)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(payload)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(properties.getEvents().getHttpTimeoutMs()))
                .then();
    }

    private Mono<Void> spool(String kind, String key, String payload, Throwable error) {
        metrics.recordEventFailure("transport");
        log.warn("Event delivery failed ({}), spooling and retrying later: {}", kind, error.getMessage());
        String spoolDir = properties.getEvents().getSpoolDir();
        if (spoolDir == null || spoolDir.isBlank()) {
            return Mono.empty();
        }
        return Mono.fromRunnable(() -> writeSpool(spoolDir, new SpoolEnvelope(kind, key, payload)))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    private void writeSpool(String spoolDir, SpoolEnvelope envelope) {
        try {
            Path dir = Path.of(spoolDir).toAbsolutePath();
            Files.createDirectories(dir);
            long count;
            try (var stream = Files.list(dir)) {
                count = stream.filter(Files::isRegularFile).count();
            }
            if (count >= properties.getEvents().getSpoolMaxFiles()) {
                List<Path> files;
                try (var stream = Files.list(dir)) {
                    files = stream.filter(Files::isRegularFile).sorted().toList();
                }
                for (int i = 0; i < files.size() - properties.getEvents().getSpoolMaxFiles() + 1; i++) {
                    Files.deleteIfExists(files.get(i));
                }
            }
            String name = envelope.kind() + "-" + System.currentTimeMillis() + "-"
                    + UUID.randomUUID() + ".json";
            Path target = dir.resolve(name);
            Path temp = dir.resolve(name + ".tmp");
            Files.writeString(temp, objectMapper.writeValueAsString(envelope), StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            log.error("Could not spool gateway event; event is lost: {}", ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${gateway.events.retry-interval-ms:5000}", initialDelay = 3000)
    public void replaySpool() {
        String spoolDir = properties.getEvents().getSpoolDir();
        if (spoolDir == null || spoolDir.isBlank() || !replaying.compareAndSet(false, true)) {
            return;
        }
        try {
            Path dir = Path.of(spoolDir).toAbsolutePath();
            if (!Files.isDirectory(dir)) {
                return;
            }
            List<Path> files = new ArrayList<>();
            try (var stream = Files.list(dir)) {
                stream.filter(Files::isRegularFile).filter(path -> path.getFileName().toString().endsWith(".json"))
                        .sorted(Comparator.comparing(path -> path.getFileName().toString())).limit(100).forEach(files::add);
            }
            for (Path file : files) {
                SpoolEnvelope envelope;
                try {
                    envelope = objectMapper.readValue(Files.readString(file, StandardCharsets.UTF_8),
                            SpoolEnvelope.class);
                } catch (IOException ex) {
                    log.error("Discarding unreadable spool file {}: {}", file, ex.getMessage());
                    Files.deleteIfExists(file);
                    continue;
                }
                try {
                    deliver(envelope.kind(), envelope.key(), envelope.payload())
                            .block(Duration.ofSeconds(5));
                    Files.deleteIfExists(file);
                } catch (RuntimeException ex) {
                    log.debug("Spool replay still failing for {}: {}", file.getFileName(), ex.getMessage());
                    break;
                }
            }
            metrics.recordSpoolSize(files.size());
        } catch (IOException | RuntimeException ex) {
            log.warn("Spool replay iteration failed: {}", ex.getMessage());
        } finally {
            replaying.set(false);
        }
    }

    public record SpoolEnvelope(String kind, String key, String payload) {
    }
}
