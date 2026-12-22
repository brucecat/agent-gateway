package io.agentgateway.dataplane.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.model.AuthIntrospection;
import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantConfig;
import io.agentgateway.common.model.TenantStatus;
import io.agentgateway.dataplane.config.ConfigManager;
import io.agentgateway.dataplane.config.ControlPlaneClient;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.config.SnapshotUpdatedEvent;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.support.GatewayAttributes;
import io.agentgateway.dataplane.support.GatewayException;
import io.agentgateway.dataplane.support.Hashing;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Key authentication with a Redis-first cache (TTL <= key expiry), a short-lived
 * local cache for outages, and a control-plane introspection fallback. Invalid
 * key results are never cached.
 */
@Slf4j
@Service
public class AuthService {

    private final DataPlaneProperties properties;
    private final ControlPlaneClient controlPlaneClient;
    private final ConfigManager configManager;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final GatewayMetrics metrics;
    private final Cache<String, AuthIntrospection> localCache;

    public AuthService(DataPlaneProperties properties, ControlPlaneClient controlPlaneClient,
                       ConfigManager configManager, ReactiveStringRedisTemplate redisTemplate,
                       ObjectMapper objectMapper, GatewayMetrics metrics) {
        this.properties = properties;
        this.controlPlaneClient = controlPlaneClient;
        this.configManager = configManager;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.localCache = Caffeine.newBuilder()
                .maximumSize(properties.getAuth().getLocalCacheMaxEntries())
                .expireAfterWrite(Duration.ofSeconds(properties.getAuth().getLocalCacheTtlSeconds()))
                .build();
    }

    public Mono<AuthContext> authenticate(ServerWebExchange exchange) {
        return authenticate(exchange.getRequest().getHeaders(), clientIp(exchange));
    }

    public Mono<AuthContext> authenticate(HttpHeaders headers, String clientIp) {
        String tenantHeader = trimToNull(headers.getFirst("X-Tenant-Id"));
        String accessKey = accessKey(headers);
        if (tenantHeader == null || accessKey == null) {
            return Mono.error(new GatewayException(HttpStatus.UNAUTHORIZED,
                    GatewayErrorCodes.MISSING_CREDENTIALS,
                    "X-Tenant-Id and X-Access-Key (or Bearer token) are required"));
        }
        if (accessKey.length() > 512) {
            return Mono.error(new GatewayException(HttpStatus.UNAUTHORIZED, GatewayErrorCodes.INVALID_KEY,
                    "Access key is malformed"));
        }
        String hash = Hashing.sha256Hex(accessKey);
        String cacheKey = "auth:key:" + hash;
        Mono<AuthIntrospection> fromRedis = Mono.empty();
        if (properties.isRedisEnabled()) {
            fromRedis = redisTemplate.opsForValue().get(cacheKey)
                    .flatMap(payload -> Mono.fromCallable(() -> objectMapper.readValue(payload,
                            AuthIntrospection.class)).subscribeOn(Schedulers.boundedElastic()))
                    .doOnNext(cached -> localCache.put(hash, cached))
                    .onErrorResume(error -> {
                        log.warn("Auth cache read failed: {}", error.getMessage());
                        metrics.recordStoreFallback("auth-cache");
                        return Mono.empty();
                    });
        }
        Mono<AuthIntrospection> resolved = fromRedis.switchIfEmpty(Mono.defer(() -> resolveAccessKey(accessKey, hash)));
        return resolved
                .flatMap(auth -> {
                    if (!auth.authenticated()) {
                        localCache.invalidate(hash);
                    }
                    return Mono.just(auth);
                })
                .flatMap(auth -> toContext(auth, tenantHeader, clientIp));
    }

    @EventListener
    public void onSnapshotUpdated(SnapshotUpdatedEvent event) {
        // Key scopes live in the auth cache, so a new snapshot version also flushes
        // the local fallback cache. Redis entries are invalidated by the control plane.
        localCache.invalidateAll();
    }

    private Mono<AuthIntrospection> resolveAccessKey(String accessKey, String hash) {
        return controlPlaneClient.introspect(accessKey)
                .flatMap(auth -> cacheIntrospection(hash, auth).thenReturn(auth))
                .onErrorResume(error -> {
                    AuthIntrospection cached = localCache.getIfPresent(hash);
                    if (cached != null && (!cached.authenticated()
                            || cached.expiresAt() == null || cached.expiresAt().isAfter(Instant.now()))) {
                        metrics.recordStoreFallback("auth-control-plane");
                        log.warn("Control plane introspection failed, using local auth cache: {}",
                                error.getMessage());
                        return Mono.just(cached);
                    }
                    log.error("Control plane introspection failed and no local auth cache entry exists: {}",
                            error.getMessage());
                    return Mono.error(new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                            GatewayErrorCodes.AUTH_SERVICE_UNAVAILABLE,
                            "Authentication service is unavailable"));
                });
    }

    private Mono<Void> cacheIntrospection(String hash, AuthIntrospection auth) {
        if (!auth.authenticated()) {
            return Mono.empty();
        }
        localCache.put(hash, auth);
        if (!properties.isRedisEnabled()) {
            return Mono.empty();
        }
        long ttlSeconds = properties.getAuth().getCacheTtlSeconds();
        if (auth.expiresAt() != null) {
            long untilExpiry = Duration.between(Instant.now(), auth.expiresAt()).toSeconds();
            ttlSeconds = Math.min(ttlSeconds, untilExpiry);
        }
        if (ttlSeconds <= 0) {
            return Mono.empty();
        }
        try {
            String payload = objectMapper.writeValueAsString(auth);
            return redisTemplate.opsForValue().set("auth:key:" + hash, payload, Duration.ofSeconds(ttlSeconds))
                    .then()
                    .onErrorResume(error -> {
                        log.warn("Auth cache write failed: {}", error.getMessage());
                        metrics.recordStoreFallback("auth-cache");
                        return Mono.empty();
                    });
        } catch (JsonProcessingException ex) {
            return Mono.empty();
        }
    }

    private Mono<AuthContext> toContext(AuthIntrospection auth, String tenantHeader, String clientIp) {
        if (!auth.authenticated()) {
            HttpStatus status = switch (auth.errorCode() == null ? "" : auth.errorCode()) {
                case GatewayErrorCodes.KEY_DISABLED, GatewayErrorCodes.KEY_EXPIRED,
                     GatewayErrorCodes.KEY_REVOKED, GatewayErrorCodes.TENANT_DISABLED -> HttpStatus.FORBIDDEN;
                default -> HttpStatus.UNAUTHORIZED;
            };
            return Mono.error(new GatewayException(status, auth.errorCode() == null ? GatewayErrorCodes.INVALID_KEY
                    : auth.errorCode(), auth.errorMessage() == null ? "Authentication failed" : auth.errorMessage()));
        }
        if (auth.expiresAt() != null && !auth.expiresAt().isAfter(Instant.now())) {
            return Mono.error(new GatewayException(HttpStatus.FORBIDDEN, GatewayErrorCodes.KEY_EXPIRED,
                    "Access key has expired"));
        }
        if (!tenantHeader.equals(auth.tenantId())) {
            return Mono.error(new GatewayException(HttpStatus.UNAUTHORIZED, GatewayErrorCodes.TENANT_MISMATCH,
                    "X-Tenant-Id does not match the access key"));
        }
        GatewaySnapshot snapshot = configManager.requireSnapshot();
        TenantConfig tenant = snapshot.tenant(auth.tenantId()).orElse(null);
        if (tenant == null || tenant.status() != TenantStatus.ACTIVE) {
            return Mono.error(new GatewayException(HttpStatus.FORBIDDEN, GatewayErrorCodes.TENANT_DISABLED,
                    "Tenant is disabled"));
        }
        if (!IpMatcher.matches(clientIp, auth.ipWhitelist())) {
            return Mono.error(new GatewayException(HttpStatus.FORBIDDEN, GatewayErrorCodes.IP_NOT_ALLOWED,
                    "Client IP is not allowed for this key"));
        }
        PolicyConfig policy = tenant.policy();
        int globalQps = snapshot.globalPolicy() == null ? 0 : snapshot.globalPolicy().getGlobalQpsLimit();
        return Mono.just(new AuthContext(tenant.tenantId(), tenant.tenantName(), auth.keyId(), auth.keyName(),
                auth.keyPrefix(), tenant, scopes(auth.allowedAgents()), scopes(auth.allowedTools()),
                scopes(auth.allowedModels()), auth.expiresAt(), clientIp, globalQps, Instant.now()));
    }

    private static Set<String> scopes(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        return new LinkedHashSet<>(values);
    }

    private static String accessKey(HttpHeaders headers) {
        String header = trimToNull(headers.getFirst("X-Access-Key"));
        if (header != null) {
            return header;
        }
        String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return trimToNull(authorization.substring("Bearer ".length()));
        }
        return null;
    }

    private String clientIp(ServerWebExchange exchange) {
        String stored = exchange.getAttribute(GatewayAttributes.CLIENT_IP);
        if (stored != null && !stored.isBlank()) {
            return stored;
        }
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "unknown";
        }
        return remote.getAddress().getHostAddress();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
