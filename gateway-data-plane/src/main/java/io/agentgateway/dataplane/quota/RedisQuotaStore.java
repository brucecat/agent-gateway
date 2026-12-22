package io.agentgateway.dataplane.quota;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Redis-backed quota primitives. Each script is a single atomic Redis command,
 * which keeps the gateway's hot path to one round trip per dimension. Tenant
 * keys share a {tenant} hash tag so the read-usage script remains valid on Redis
 * Cluster.
 */
@Component
public class RedisQuotaStore implements QuotaStore {

    private static final long KEY_TTL_SECONDS = 172_800L;
    private static final RedisScript<List> QPS_SCRIPT = script("lua/qps_bucket.lua");
    private static final RedisScript<List> DAILY_SCRIPT = script("lua/daily_counter.lua");
    private static final RedisScript<Long> DECREMENT_SCRIPT = new DefaultRedisScript<>(
            "return redis.call('DECR', KEYS[1])", Long.class);
    private static final RedisScript<List> CONNECTION_ACQUIRE_SCRIPT = script("lua/connection_acquire.lua");
    private static final RedisScript<Long> CONNECTION_RELEASE_SCRIPT = new DefaultRedisScript<>(
            "redis.call('ZREM', KEYS[1], ARGV[1]) return redis.call('ZCARD', KEYS[1])", Long.class);
    private static final RedisScript<List> RESERVE_SCRIPT = script("lua/token_reserve.lua");
    private static final RedisScript<List> SETTLE_SCRIPT = script("lua/token_settle.lua");
    private static final RedisScript<List> RELEASE_SCRIPT = script("lua/token_release.lua");
    private static final RedisScript<List> READ_USAGE_SCRIPT = script("lua/read_usage.lua");

    private final ReactiveStringRedisTemplate redisTemplate;

    public RedisQuotaStore(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Mono<RateLimitDecision> consumeQps(String key, int limit) {
        return evaluate(QPS_SCRIPT, List.of(key), Integer.toString(limit), Integer.toString(limit),
                Long.toString(KEY_TTL_SECONDS)).map(values ->
                new RateLimitDecision(asBoolean(values, 0), asLong(values, 1), asLong(values, 2)));
    }

    @Override
    public Mono<DailyDecision> consumeDaily(String key, long limit) {
        return evaluate(DAILY_SCRIPT, List.of(key), Long.toString(limit), Long.toString(KEY_TTL_SECONDS))
                .map(values -> new DailyDecision(asBoolean(values, 0), asLong(values, 1)));
    }

    @Override
    public Mono<Void> decrementDaily(String key) {
        return evaluateLong(DECREMENT_SCRIPT, List.of(key)).then();
    }

    @Override
    public Mono<ConnectionDecision> acquireConnection(String key, String connectionId, int limit,
                                                      long staleBeforeMillis) {
        long now = System.currentTimeMillis();
        return evaluate(CONNECTION_ACQUIRE_SCRIPT, List.of(key), connectionId, Long.toString(now),
                Integer.toString(limit), Long.toString(staleBeforeMillis), Long.toString(KEY_TTL_SECONDS))
                .map(values -> new ConnectionDecision(asBoolean(values, 0), (int) asLong(values, 1)));
    }

    @Override
    public Mono<Void> releaseConnection(String key, String connectionId) {
        return evaluateLong(CONNECTION_RELEASE_SCRIPT, List.of(key), connectionId).then();
    }

    @Override
    public Mono<TokenDecision> reserveTokens(String key, long limit, long amount, String requestId) {
        return evaluate(RESERVE_SCRIPT, List.of(key), Long.toString(limit), Long.toString(amount), requestId,
                Long.toString(KEY_TTL_SECONDS)).map(values -> new TokenDecision(asBoolean(values, 0),
                asLong(values, 1), asLong(values, 2), asLong(values, 3)));
    }

    @Override
    public Mono<TokenSettlement> settleTokens(String key, String requestId, long actualTokens) {
        return evaluate(SETTLE_SCRIPT, List.of(key), requestId, Long.toString(actualTokens),
                Long.toString(KEY_TTL_SECONDS)).map(values -> new TokenSettlement(asLong(values, 0),
                asLong(values, 1)));
    }

    @Override
    public Mono<TokenSettlement> releaseTokens(String key, String requestId) {
        return evaluate(RELEASE_SCRIPT, List.of(key), requestId, Long.toString(KEY_TTL_SECONDS))
                .map(values -> new TokenSettlement(asLong(values, 0), asLong(values, 1)));
    }

    @Override
    public Mono<UsageCounters> readUsage(String requestKey, String tokenKey, String connectionKey,
                                         long staleBeforeMillis) {
        return evaluate(READ_USAGE_SCRIPT, List.of(requestKey, tokenKey, connectionKey),
                Long.toString(staleBeforeMillis)).map(values -> new UsageCounters(asLong(values, 0),
                asLong(values, 1), asLong(values, 2), (int) asLong(values, 3)));
    }

    private Mono<List<Long>> evaluate(RedisScript<List> script, List<String> keys, String... args) {
        return redisTemplate.execute(script, keys, (Object[]) args).next().map(values -> values.stream()
                .map(RedisQuotaStore::number).toList());
    }

    private Mono<Long> evaluateLong(RedisScript<Long> script, List<String> keys, Object... args) {
        return redisTemplate.execute(script, keys, args).next();
    }

    private static long asLong(List<Long> values, int index) {
        return values.size() > index && values.get(index) != null ? values.get(index) : 0L;
    }

    private static boolean asBoolean(List<Long> values, int index) {
        return asLong(values, index) > 0;
    }

    private static Long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ex) {
                return 0L;
            }
        }
        return 0L;
    }

    private static RedisScript<List> script(String location) {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(location));
        script.setResultType(List.class);
        return script;
    }
}
