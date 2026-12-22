package io.agentgateway.controlplane.service;

import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.controlplane.config.GatewayControlPlaneProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConfigPublisher {

    public static final String CONFIG_CURRENT_KEY = "gateway:config:current";
    public static final String CONFIG_VERSION_KEY = "gateway:config:version";
    public static final String CONFIG_CHANNEL = "gateway:config:changed";

    private final GatewayControlPlaneProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ApisixSyncService apisixSyncService;

    public PublishResult publish(GatewaySnapshot snapshot, String payload) {
        boolean redisPublished = false;
        if (properties.isRedisEnabled()) {
            StringRedisTemplate template = redisTemplateProvider.getIfAvailable();
            if (template == null) {
                log.warn("Redis publishing is enabled but no StringRedisTemplate is available");
            } else {
                try {
                    template.opsForValue().set(CONFIG_CURRENT_KEY, payload);
                    template.opsForValue().set(CONFIG_VERSION_KEY, Long.toString(snapshot.version()));
                    template.opsForValue().set(CONFIG_CURRENT_KEY + ":v" + snapshot.version(), payload,
                            Duration.ofHours(1));
                    template.convertAndSend(CONFIG_CHANNEL, Long.toString(snapshot.version()));
                    redisPublished = true;
                } catch (RuntimeException ex) {
                    log.warn("Could not publish config version {} to Redis: {}", snapshot.version(), ex.getMessage());
                }
            }
        }

        boolean apisixSynced = false;
        if (properties.getApisix().isEnabled()) {
            try {
                apisixSyncService.sync(snapshot);
                apisixSynced = true;
            } catch (RuntimeException ex) {
                log.warn("Could not sync APISIX edge config for version {}: {}", snapshot.version(), ex.getMessage());
            }
        }
        return new PublishResult(redisPublished, apisixSynced);
    }

    public record PublishResult(boolean redisPublished, boolean apisixSynced) {
    }
}
