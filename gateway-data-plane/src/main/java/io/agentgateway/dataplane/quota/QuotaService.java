package io.agentgateway.dataplane.quota;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.support.GatewayException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;

/**
 * Admission control composition: QPS (tenant + global), streaming connection
 * slots, daily request counters and daily token reservations. A lease is either
 * settled with real usage or released/rolled back.
 */
@Slf4j
@Service
public class QuotaService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.BASIC_ISO_DATE;

    private final QuotaStore store;
    private final GatewayMetrics metrics;
    private final ZoneId zone;

    public QuotaService(QuotaStore store, GatewayMetrics metrics, DataPlaneProperties properties) {
        this.store = store;
        this.metrics = metrics;
        this.zone = ZoneId.of(properties.getQuota().getZone());
    }

    public Mono<QuotaAdmission> admit(AuthContext auth, String requestId, long tokenEstimate, boolean streaming,
                                      boolean countDailyRequest, boolean reserveTokens) {
        ZonedDateTime now = ZonedDateTime.now(zone);
        String date = now.toLocalDate().format(DATE_FORMAT);
        String requestKey = requestKey(auth.tenantId(), date);
        String tokenKey = tokenKey(auth.tenantId(), date);
        String connectionKey = connectionKey(auth.tenantId());
        AdmissionBuilder builder = new AdmissionBuilder(auth.tenantId(), date, requestId, requestKey, tokenKey,
                connectionKey);
        long deadline = System.nanoTime() + Math.max(0, auth.policy().getQueueMaxWaitMs()) * 1_000_000L;

        Mono<Void> chain = consumeQps(tenantQpsKey(auth.tenantId()), auth.policy().getQpsLimit(), auth, streaming,
                deadline)
                .then(Mono.defer(() -> consumeQps(globalQpsKey(), auth.globalQpsLimit(), auth, streaming, deadline)))
                .then(Mono.defer(() -> {
                    if (!streaming) {
                        return Mono.empty();
                    }
                    long staleBefore = System.currentTimeMillis() - Math.max(60_000L,
                            auth.policy().getRequestTimeoutMs() + 60_000L);
                    return store.acquireConnection(connectionKey, requestId, auth.policy().getMaxSseConnections(),
                                    staleBefore)
                            .flatMap(decision -> {
                                if (!decision.allowed()) {
                                    metrics.recordQuotaExhausted(auth.tenantId(), "sse_connections");
                                    return Mono.error(new GatewayException(HttpStatus.TOO_MANY_REQUESTS,
                                            GatewayErrorCodes.SSE_CONNECTION_LIMIT_EXCEEDED,
                                            "Concurrent streaming connection limit exceeded", 1));
                                }
                                builder.connectionId = requestId;
                                return Mono.empty();
                            });
                }))
                .then(Mono.defer(() -> {
                    if (!countDailyRequest) {
                        return Mono.empty();
                    }
                    return store.consumeDaily(requestKey, auth.policy().getDailyRequestLimit())
                            .flatMap(decision -> {
                                if (!decision.allowed()) {
                                    metrics.recordQuotaExhausted(auth.tenantId(), "daily_requests");
                                    return Mono.error(new GatewayException(HttpStatus.TOO_MANY_REQUESTS,
                                            GatewayErrorCodes.DAILY_REQUEST_QUOTA_EXCEEDED,
                                            "Daily request quota exceeded", (int) secondsUntilReset(now)));
                                }
                                builder.dailyRequestCounted = true;
                                return Mono.empty();
                            });
                }))
                .then(Mono.defer(() -> {
                    if (!reserveTokens) {
                        return Mono.empty();
                    }
                    return store.reserveTokens(tokenKey, auth.policy().getDailyTokenLimit(), tokenEstimate, requestId)
                            .flatMap(decision -> {
                                if (!decision.allowed()) {
                                    metrics.recordQuotaExhausted(auth.tenantId(), "daily_tokens");
                                    return Mono.error(new GatewayException(HttpStatus.TOO_MANY_REQUESTS,
                                            GatewayErrorCodes.DAILY_TOKEN_QUOTA_EXCEEDED,
                                            "Daily token quota exceeded", (int) secondsUntilReset(now)));
                                }
                                builder.reservedTokens = decision.reservedAmount();
                                return Mono.empty();
                            });
                }));

        return chain.then(Mono.fromSupplier(builder::build))
                .onErrorResume(error -> rollback(builder)
                        .then(Mono.error(error)));
    }

    public Mono<Void> settle(QuotaAdmission admission, long actualTokens) {
        Mono<Void> result = Mono.empty();
        if (admission.reservedTokens() > 0) {
            result = result.then(store.settleTokens(admission.tokenKey(), admission.requestId(), actualTokens)
                    .then());
        }
        if (admission.connectionId() != null) {
            result = result.then(store.releaseConnection(admission.connectionKey(), admission.connectionId()));
        }
        return result.onErrorResume(error -> {
            log.warn("Quota settlement failed for request {}: {}", admission.requestId(), error.getMessage());
            return Mono.empty();
        });
    }

    public Mono<Void> release(QuotaAdmission admission) {
        Mono<Void> result = Mono.empty();
        if (admission.reservedTokens() > 0) {
            result = result.then(store.releaseTokens(admission.tokenKey(), admission.requestId())
                    .onErrorResume(error -> {
                        log.warn("Token release failed for {}: {}", admission.requestId(), error.getMessage());
                        return Mono.empty();
                    })
                    .then());
        }
        if (admission.dailyRequestCounted()) {
            result = result.then(store.decrementDaily(admission.requestKey())
                    .onErrorResume(error -> {
                        log.warn("Daily request rollback failed for {}: {}", admission.requestId(),
                                error.getMessage());
                        return Mono.empty();
                    }));
        }
        if (admission.connectionId() != null) {
            result = result.then(store.releaseConnection(admission.connectionKey(), admission.connectionId())
                    .onErrorResume(error -> {
                        log.warn("Connection release failed for {}: {}", admission.requestId(), error.getMessage());
                        return Mono.empty();
                    }));
        }
        return result;
    }

    public Mono<QuotaInfo> info(AuthContext auth) {
        ZonedDateTime now = ZonedDateTime.now(zone);
        String date = now.toLocalDate().format(DATE_FORMAT);
        long staleBefore = System.currentTimeMillis() - Math.max(60_000L,
                auth.policy().getRequestTimeoutMs() + 60_000L);
        return store.readUsage(requestKey(auth.tenantId(), date), tokenKey(auth.tenantId(), date),
                        connectionKey(auth.tenantId()), staleBefore)
                .map(counters -> {
                    long tokenLimit = auth.policy().getDailyTokenLimit();
                    return new QuotaInfo(auth.tenantId(), date, auth.policy().getQpsLimit(), auth.globalQpsLimit(),
                            auth.policy().getDailyRequestLimit(), counters.requests(),
                            remaining(auth.policy().getDailyRequestLimit(), counters.requests()),
                            tokenLimit, counters.usedTokens(), counters.reservedTokens(),
                            remaining(tokenLimit, counters.usedTokens() + counters.reservedTokens()),
                            auth.policy().getMaxSseConnections(), counters.activeConnections(), Instant.now());
                });
    }

    private Mono<RateLimitDecision> consumeQps(String key, int limit, AuthContext auth, boolean streaming,
                                               long deadlineNanos) {
        if (limit <= 0) {
            return Mono.just(new RateLimitDecision(true, -1, 0));
        }
        return store.consumeQps(key, limit).flatMap(decision -> {
            if (decision.allowed()) {
                return Mono.just(decision);
            }
            if (!auth.policy().isQueueOnRateLimit() || streaming) {
                return rateLimited(auth, decision);
            }
            long remainingMillis = (deadlineNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMillis <= 0 || decision.retryAfterMs() > remainingMillis) {
                return rateLimited(auth, decision);
            }
            long waitMillis = Math.max(1, Math.min(decision.retryAfterMs(), remainingMillis));
            metrics.recordQueueWait(auth.tenantId(), waitMillis);
            return Mono.delay(Duration.ofMillis(waitMillis))
                    .then(Mono.defer(() -> consumeQps(key, limit, auth, false, deadlineNanos)));
        });
    }

    private Mono<RateLimitDecision> rateLimited(AuthContext auth, RateLimitDecision decision) {
        metrics.recordRateLimited(auth.tenantId(), "qps");
        int retryAfterSeconds = (int) Math.max(1, (decision.retryAfterMs() + 999) / 1000);
        return Mono.error(new GatewayException(HttpStatus.TOO_MANY_REQUESTS, GatewayErrorCodes.RATE_LIMITED,
                "Rate limit exceeded", retryAfterSeconds));
    }

    private Mono<Void> rollback(AdmissionBuilder builder) {
        Mono<Void> result = Mono.empty();
        if (builder.reservedTokens > 0) {
            result = result.then(store.releaseTokens(builder.tokenKey, builder.requestId)
                    .onErrorResume(error -> Mono.empty()).then());
        }
        if (builder.dailyRequestCounted) {
            result = result.then(store.decrementDaily(builder.requestKey)
                    .onErrorResume(error -> Mono.empty()));
        }
        if (builder.connectionId != null) {
            result = result.then(store.releaseConnection(builder.connectionKey, builder.connectionId)
                    .onErrorResume(error -> Mono.empty()));
        }
        return result;
    }

    private long secondsUntilReset(ZonedDateTime now) {
        ZonedDateTime nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(zone);
        return Math.max(1, ChronoUnit.SECONDS.between(now, nextMidnight));
    }

    private static long remaining(long limit, long used) {
        return limit <= 0 ? -1 : Math.max(0, limit - used);
    }

    private static String tenantQpsKey(String tenantId) {
        return "tenant:{" + tenantId + "}:qps:window";
    }

    private static String globalQpsKey() {
        return "gateway:qps:global";
    }

    private static String requestKey(String tenantId, String date) {
        return "tenant:{" + tenantId + "}:req:daily:" + date;
    }

    private static String tokenKey(String tenantId, String date) {
        return "tenant:{" + tenantId + "}:token:daily:" + date;
    }

    private static String connectionKey(String tenantId) {
        return "tenant:{" + tenantId + "}:sse:conn";
    }

    private static final class AdmissionBuilder {
        private final String tenantId;
        private final String date;
        private final String requestId;
        private final String requestKey;
        private final String tokenKey;
        private final String connectionKey;
        private String connectionId;
        private long reservedTokens;
        private boolean dailyRequestCounted;

        private AdmissionBuilder(String tenantId, String date, String requestId, String requestKey, String tokenKey,
                                 String connectionKey) {
            this.tenantId = tenantId;
            this.date = date;
            this.requestId = requestId;
            this.requestKey = requestKey;
            this.tokenKey = tokenKey;
            this.connectionKey = connectionKey;
        }

        private QuotaAdmission build() {
            return new QuotaAdmission(tenantId, date, requestId, requestKey, tokenKey, connectionKey, connectionId,
                    reservedTokens, dailyRequestCounted);
        }
    }
}
