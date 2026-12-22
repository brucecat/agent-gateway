package io.agentgateway.dataplane.quota;

import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-instance fallback used when Redis is unavailable. Limits are therefore
 * wider than the cluster-wide limits (a small overshoot is accepted by design).
 */
@Component
public class InMemoryQuotaStore implements QuotaStore {

    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DailyCounter> daily = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConnectionSet> connections = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, TokenAccount> tokens = new ConcurrentHashMap<>();

    @Override
    public Mono<RateLimitDecision> consumeQps(String key, int limit) {
        return Mono.fromSupplier(() -> buckets.computeIfAbsent(key, ignored -> new TokenBucket())
                .tryConsume(limit, System.currentTimeMillis()));
    }

    @Override
    public Mono<DailyDecision> consumeDaily(String key, long limit) {
        return Mono.fromSupplier(() -> daily.computeIfAbsent(key, ignored -> new DailyCounter()).consume(limit));
    }

    @Override
    public Mono<Void> decrementDaily(String key) {
        return Mono.fromRunnable(() -> {
            DailyCounter counter = daily.get(key);
            if (counter != null) {
                counter.decrement();
            }
        });
    }

    @Override
    public Mono<ConnectionDecision> acquireConnection(String key, String connectionId, int limit,
                                                      long staleBeforeMillis) {
        return Mono.fromSupplier(() -> connections.computeIfAbsent(key, ignored -> new ConnectionSet())
                .acquire(connectionId, limit, staleBeforeMillis, System.currentTimeMillis()));
    }

    @Override
    public Mono<Void> releaseConnection(String key, String connectionId) {
        return Mono.fromRunnable(() -> {
            ConnectionSet set = connections.get(key);
            if (set != null) {
                set.release(connectionId);
            }
        });
    }

    @Override
    public Mono<TokenDecision> reserveTokens(String key, long limit, long amount, String requestId) {
        return Mono.fromSupplier(() -> tokens.computeIfAbsent(key, ignored -> new TokenAccount())
                .reserve(limit, amount, requestId));
    }

    @Override
    public Mono<TokenSettlement> settleTokens(String key, String requestId, long actualTokens) {
        return Mono.fromSupplier(() -> {
            TokenAccount account = tokens.computeIfAbsent(key, ignored -> new TokenAccount());
            return account.settle(requestId, actualTokens);
        });
    }

    @Override
    public Mono<TokenSettlement> releaseTokens(String key, String requestId) {
        return Mono.fromSupplier(() -> {
            TokenAccount account = tokens.computeIfAbsent(key, ignored -> new TokenAccount());
            return account.release(requestId);
        });
    }

    @Override
    public Mono<UsageCounters> readUsage(String requestKey, String tokenKey, String connectionKey,
                                         long staleBeforeMillis) {
        return Mono.fromSupplier(() -> {
            DailyCounter counter = daily.get(requestKey);
            TokenAccount account = tokens.get(tokenKey);
            ConnectionSet set = connections.get(connectionKey);
            return new UsageCounters(counter == null ? 0 : counter.used,
                    account == null ? 0 : account.used,
                    account == null ? 0 : account.reserved,
                    set == null ? 0 : set.active(staleBeforeMillis));
        });
    }

    private static final class TokenBucket {
        private double tokens = -1;
        private long lastMillis;

        synchronized RateLimitDecision tryConsume(int limit, long now) {
            if (limit <= 0) {
                return new RateLimitDecision(true, -1, 0);
            }
            if (tokens < 0) {
                tokens = limit;
                lastMillis = now;
            } else if (now > lastMillis) {
                tokens = Math.min(limit, tokens + (now - lastMillis) * limit / 1000.0);
                lastMillis = now;
            }
            if (tokens >= 1) {
                tokens -= 1;
                return new RateLimitDecision(true, (long) Math.floor(tokens), 0);
            }
            long retry = (long) Math.ceil((1 - tokens) * 1000.0 / limit);
            return new RateLimitDecision(false, 0, Math.max(1, retry));
        }
    }

    private static final class DailyCounter {
        private long used;

        synchronized DailyDecision consume(long limit) {
            if (limit > 0 && used >= limit) {
                return new DailyDecision(false, used);
            }
            used++;
            return new DailyDecision(true, used);
        }

        synchronized void decrement() {
            if (used > 0) {
                used--;
            }
        }
    }

    private static final class ConnectionSet {
        private final Map<String, Long> active = new HashMap<>();

        synchronized ConnectionDecision acquire(String connectionId, int limit, long staleBefore, long now) {
            prune(staleBefore);
            if (limit > 0 && active.size() >= limit) {
                return new ConnectionDecision(false, active.size());
            }
            active.put(connectionId, now);
            return new ConnectionDecision(true, active.size());
        }

        synchronized void release(String connectionId) {
            active.remove(connectionId);
        }

        synchronized int active(long staleBefore) {
            prune(staleBefore);
            return active.size();
        }

        private void prune(long staleBefore) {
            Iterator<Map.Entry<String, Long>> iterator = active.entrySet().iterator();
            while (iterator.hasNext()) {
                if (iterator.next().getValue() < staleBefore) {
                    iterator.remove();
                }
            }
        }
    }

    private static final class TokenAccount {
        private long used;
        private long reserved;
        private final Map<String, Long> reservations = new HashMap<>();

        synchronized TokenDecision reserve(long limit, long amount, String requestId) {
            Long existing = reservations.get(requestId);
            if (existing != null) {
                return new TokenDecision(true, used, reserved, existing);
            }
            if (limit > 0 && used + reserved + amount > limit) {
                return new TokenDecision(false, used, reserved, 0);
            }
            reservations.put(requestId, amount);
            reserved += amount;
            return new TokenDecision(true, used, reserved, amount);
        }

        synchronized TokenSettlement settle(String requestId, long actual) {
            Long amount = reservations.remove(requestId);
            if (amount != null) {
                reserved = Math.max(0, reserved - amount);
                used += actual;
            }
            return new TokenSettlement(used, reserved);
        }

        synchronized TokenSettlement release(String requestId) {
            Long amount = reservations.remove(requestId);
            if (amount != null) {
                reserved = Math.max(0, reserved - amount);
            }
            return new TokenSettlement(used, reserved);
        }
    }
}
