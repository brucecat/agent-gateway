package io.agentgateway.dataplane.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.support.GatewayException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps the last good control-plane snapshot in memory and on disk. Redis is
 * preferred when enabled; the control plane REST endpoint is the fallback; the
 * local file is the last line of defence. The data plane keeps serving during a
 * control-plane outage.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConfigManager {

    private final DataPlaneProperties properties;
    private final ControlPlaneClient controlPlaneClient;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final GatewayMetrics metrics;

    private final AtomicReference<GatewaySnapshot> current = new AtomicReference<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile long lastAttemptVersion;

    @PostConstruct
    void loadLocalCache() {
        String cacheFile = properties.getConfig().getCacheFile();
        if (cacheFile == null || cacheFile.isBlank()) {
            return;
        }
        Path path = Path.of(cacheFile);
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            GatewaySnapshot snapshot = objectMapper.readValue(Files.readString(path, StandardCharsets.UTF_8),
                    GatewaySnapshot.class);
            current.set(snapshot);
            lastAttemptVersion = snapshot.version();
            log.info("Loaded cached gateway config version {} from {}", snapshot.version(), path.toAbsolutePath());
        } catch (IOException | RuntimeException ex) {
            log.warn("Could not load cached gateway config from {}: {}", path, ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${gateway.config.refresh-interval-ms:2000}", initialDelay = 0)
    public void scheduledRefresh() {
        refreshOnce().subscribe();
    }

    public Mono<GatewaySnapshot> refreshOnce() {
        if (!refreshing.compareAndSet(false, true)) {
            return Mono.justOrEmpty(current.get());
        }
        return loadFromSource()
                .flatMap(this::apply)
                .doOnSuccess(snapshot -> {
                    refreshing.set(false);
                    metrics.recordConfigRefresh(true, snapshot.version());
                })
                .doOnError(error -> {
                    refreshing.set(false);
                    log.warn("Config refresh failed, keeping version {}: {}", current.get() == null ? "none"
                            : current.get().version(), error.getMessage());
                    metrics.recordConfigRefresh(false, current.get() == null ? 0 : current.get().version());
                })
                .onErrorResume(error -> Mono.justOrEmpty(current.get()));
    }

    public Optional<GatewaySnapshot> currentSnapshot() {
        return Optional.ofNullable(current.get());
    }

    public GatewaySnapshot requireSnapshot() {
        GatewaySnapshot snapshot = current.get();
        if (snapshot == null) {
            throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, GatewayErrorCodes.CONFIG_NOT_READY,
                    "Gateway configuration is not ready");
        }
        return snapshot;
    }

    public long currentVersion() {
        GatewaySnapshot snapshot = current.get();
        return snapshot == null ? 0 : snapshot.version();
    }

    private Mono<GatewaySnapshot> loadFromSource() {
        Mono<GatewaySnapshot> redis = Mono.empty();
        if (properties.isRedisEnabled()) {
            redis = redisTemplate.opsForValue().get(properties.getConfig().getRedisKey())
                    .flatMap(this::parse)
                    .onErrorResume(error -> {
                        log.warn("Could not read gateway config from Redis: {}", error.getMessage());
                        return Mono.empty();
                    });
        }
        Mono<GatewaySnapshot> fallback = controlPlaneClient.fetchSnapshot()
                .onErrorResume(error -> {
                    log.debug("Could not read gateway config from control plane: {}", error.getMessage());
                    return Mono.empty();
                });
        return redis.switchIfEmpty(fallback);
    }

    private Mono<GatewaySnapshot> parse(String payload) {
        return Mono.fromCallable(() -> objectMapper.readValue(payload, GatewaySnapshot.class))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<GatewaySnapshot> apply(GatewaySnapshot snapshot) {
        GatewaySnapshot existing = current.get();
        if (existing != null && snapshot.version() <= existing.version()) {
            return Mono.just(existing);
        }
        return Mono.fromRunnable(() -> {
                    current.set(snapshot);
                    lastAttemptVersion = snapshot.version();
                    eventPublisher.publishEvent(new SnapshotUpdatedEvent(snapshot.version()));
                    writeCache(snapshot);
                    log.info("Applied gateway config version {} ({} tenants, {} agent routes, {} model routes, "
                                    + "{} tool routes)", snapshot.version(),
                            snapshot.tenants() == null ? 0 : snapshot.tenants().size(),
                            snapshot.agentRoutes() == null ? 0 : snapshot.agentRoutes().size(),
                            snapshot.modelRoutes() == null ? 0 : snapshot.modelRoutes().size(),
                            snapshot.toolRoutes() == null ? 0 : snapshot.toolRoutes().size());
                })
                .subscribeOn(Schedulers.boundedElastic())
                .thenReturn(snapshot);
    }

    private void writeCache(GatewaySnapshot snapshot) {
        String cacheFile = properties.getConfig().getCacheFile();
        if (cacheFile == null || cacheFile.isBlank()) {
            return;
        }
        Path path = Path.of(cacheFile).toAbsolutePath();
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temp, objectMapper.writeValueAsString(snapshot), StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            log.warn("Could not write gateway config cache {}: {}", path, ex.getMessage());
        }
    }
}
