package io.agentgateway.dataplane.circuit;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryCircuitBreakerStoreTest {

    @Test
    void opensOnConsecutiveFailuresAndClosesAfterSuccessfulHalfOpenProbe() {
        MutableClock clock = new MutableClock();
        InMemoryCircuitBreakerStore store = new InMemoryCircuitBreakerStore(clock);
        CircuitSettings settings = new CircuitSettings(true, 10, 20, 0.3, 2, 30, 1);
        assertThat(store.beforeCall("a", settings).block().allowed()).isTrue();
        store.record("a", settings, false).block();
        store.record("a", settings, false).block();
        CircuitDecision open = store.beforeCall("a", settings).block();
        assertThat(open.allowed()).isFalse();
        assertThat(open.state()).isEqualTo("OPEN");
        assertThat(open.retryAfterMs()).isPositive();

        clock.advanceMillis(31_000);
        CircuitDecision halfOpen = store.beforeCall("a", settings).block();
        assertThat(halfOpen.allowed()).isTrue();
        assertThat(halfOpen.state()).isEqualTo("HALF_OPEN");
        store.record("a", settings, true).block();
        assertThat(store.beforeCall("a", settings).block().allowed()).isTrue();
    }

    @Test
    void thresholdUsesTheSlidingWindowAndFailedHalfOpenProbeReopens() {
        MutableClock clock = new MutableClock();
        InMemoryCircuitBreakerStore store = new InMemoryCircuitBreakerStore(clock);
        CircuitSettings settings = new CircuitSettings(true, 10, 4, 0.5, 100, 30, 1);
        store.record("b", settings, true).block();
        store.record("b", settings, true).block();
        store.record("b", settings, false).block();
        store.record("b", settings, false).block();
        assertThat(store.beforeCall("b", settings).block().allowed()).isTrue();
        store.record("b", settings, false).block();
        CircuitDecision open = store.beforeCall("b", settings).block();
        assertThat(open.allowed()).isFalse();

        clock.advanceMillis(31_000);
        assertThat(store.beforeCall("b", settings).block().allowed()).isTrue();
        store.record("b", settings, false).block();
        assertThat(store.beforeCall("b", settings).block().allowed()).isFalse();

        clock.advanceMillis(31_000);
        assertThat(store.beforeCall("b", settings).block().allowed()).isTrue();
        store.record("b", settings, true).block();
        assertThat(store.beforeCall("b", settings).block().allowed()).isTrue();
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_700_000_000_000L);

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }
}
