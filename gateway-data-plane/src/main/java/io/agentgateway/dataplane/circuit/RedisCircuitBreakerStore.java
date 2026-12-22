package io.agentgateway.dataplane.circuit;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

@Component
public class RedisCircuitBreakerStore implements CircuitBreakerStore {

    private static final long TTL_SECONDS = 3600L;
    private static final RedisScript<List> BEFORE_SCRIPT = script("lua/circuit_before.lua", List.class);
    private static final RedisScript<Long> RECORD_SCRIPT = script("lua/circuit_record.lua", Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    public RedisCircuitBreakerStore(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Mono<CircuitDecision> beforeCall(String key, CircuitSettings settings) {
        List<String> keys = List.of(stateKey(key));
        String[] args = {Integer.toString(settings.halfOpenProbes()), Integer.toString(settings.openSeconds()),
                Long.toString(TTL_SECONDS)};
        return redisTemplate.execute(BEFORE_SCRIPT, keys, (Object[]) args).next()
                .map(values -> {
                    int state = ((Number) values.get(0)).intValue();
                    boolean allowed = ((Number) values.get(1)).intValue() == 1;
                    long retryAfter = ((Number) values.get(2)).longValue();
                    return new CircuitDecision(allowed, stateName(state), retryAfter);
                });
    }

    @Override
    public Mono<Integer> record(String key, CircuitSettings settings, boolean success) {
        List<String> keys = List.of(stateKey(key), eventKey(key, "ok"), eventKey(key, "fail"));
        Object[] args = {
                success ? "1" : "0",
                Long.toString(settings.windowSeconds() * 1000L),
                Integer.toString(settings.minRequests()),
                Double.toString(settings.errorRateThreshold()),
                Integer.toString(settings.consecutiveFailures()),
                Integer.toString(settings.openSeconds()),
                Integer.toString(settings.halfOpenProbes()),
                Long.toString(TTL_SECONDS),
                UUID.randomUUID().toString()
        };
        return redisTemplate.execute(RECORD_SCRIPT, keys, args).next().map(Number::intValue);
    }

    private static String stateKey(String key) {
        return "cb:{" + key + "}:state";
    }

    private static String eventKey(String key, String suffix) {
        return "cb:{" + key + "}:" + suffix;
    }

    private static String stateName(int code) {
        return switch (code) {
            case 1 -> "OPEN";
            case 2 -> "HALF_OPEN";
            default -> "CLOSED";
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> RedisScript<T> script(String location, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(location));
        script.setResultType(resultType);
        return script;
    }
}
