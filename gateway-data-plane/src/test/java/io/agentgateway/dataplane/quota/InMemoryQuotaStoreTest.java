package io.agentgateway.dataplane.quota;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryQuotaStoreTest {

    private final InMemoryQuotaStore store = new InMemoryQuotaStore();

    @Test
    void qpsBucketLimitsBurstAndReportsRetry() {
        RateLimitDecision first = store.consumeQps("qps", 1).block();
        RateLimitDecision second = store.consumeQps("qps", 1).block();
        assertThat(first.allowed()).isTrue();
        assertThat(second.allowed()).isFalse();
        assertThat(second.retryAfterMs()).isPositive();
        assertThat(store.consumeQps("unlimited", 0).block().allowed()).isTrue();
    }

    @Test
    void dailyCounterSupportsRollback() {
        assertThat(store.consumeDaily("daily", 2).block().allowed()).isTrue();
        assertThat(store.consumeDaily("daily", 2).block().allowed()).isTrue();
        DailyDecision denied = store.consumeDaily("daily", 2).block();
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.used()).isEqualTo(2);
        store.decrementDaily("daily").block();
        assertThat(store.consumeDaily("daily", 2).block().allowed()).isTrue();
    }

    @Test
    void tokenReservationSettlesAndReleases() {
        TokenDecision first = store.reserveTokens("tokens", 100, 40, "r1").block();
        assertThat(first.allowed()).isTrue();
        assertThat(first.reservedAmount()).isEqualTo(40);
        assertThat(store.reserveTokens("tokens", 100, 70, "r2").block().allowed()).isFalse();

        TokenSettlement settled = store.settleTokens("tokens", "r1", 30).block();
        assertThat(settled.used()).isEqualTo(30);
        assertThat(settled.reserved()).isZero();
        assertThat(store.reserveTokens("tokens", 100, 70, "r2").block().allowed()).isTrue();
        store.releaseTokens("tokens", "r2").block();
        UsageCounters counters = store.readUsage("daily", "tokens", "connections", 0).block();
        assertThat(counters.usedTokens()).isEqualTo(30);
        assertThat(counters.reservedTokens()).isZero();
    }

    @Test
    void connectionSlotsAreFiniteAndPrunable() {
        ConnectionDecision first = store.acquireConnection("conn", "c1", 1, Long.MIN_VALUE).block();
        assertThat(first.allowed()).isTrue();
        assertThat(store.acquireConnection("conn", "c2", 1, Long.MIN_VALUE).block().allowed()).isFalse();
        store.releaseConnection("conn", "c1").block();
        assertThat(store.acquireConnection("conn", "c2", 1, Long.MIN_VALUE).block().allowed()).isTrue();
        assertThat(store.readUsage("daily", "tokens", "conn", Long.MAX_VALUE).block().activeConnections())
                .isZero();
    }
}
