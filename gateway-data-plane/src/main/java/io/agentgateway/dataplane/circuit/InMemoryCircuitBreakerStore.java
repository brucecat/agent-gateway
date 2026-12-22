package io.agentgateway.dataplane.circuit;

import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class InMemoryCircuitBreakerStore implements CircuitBreakerStore {

    private final ConcurrentHashMap<String, LocalState> states = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryCircuitBreakerStore() {
        this(Clock.systemUTC());
    }

    InMemoryCircuitBreakerStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Mono<CircuitDecision> beforeCall(String key, CircuitSettings settings) {
        return Mono.fromSupplier(() -> states.computeIfAbsent(key, ignored -> new LocalState())
                .beforeCall(settings, clock.millis()));
    }

    @Override
    public Mono<Integer> record(String key, CircuitSettings settings, boolean success) {
        return Mono.fromSupplier(() -> states.computeIfAbsent(key, ignored -> new LocalState())
                .record(settings, success, clock.millis()));
    }

    private static final class LocalState {
        private String state = "CLOSED";
        private long openUntil;
        private int probes;
        private int probesOk;
        private long failStreak;
        private final Deque<Long> ok = new ArrayDeque<>();
        private final Deque<Long> fail = new ArrayDeque<>();

        synchronized CircuitDecision beforeCall(CircuitSettings settings, long now) {
            if (state.equals("CLOSED")) {
                return new CircuitDecision(true, state, 0);
            }
            if (state.equals("OPEN")) {
                if (now < openUntil) {
                    return new CircuitDecision(false, state, openUntil - now);
                }
                state = "HALF_OPEN";
                probes = 0;
                probesOk = 0;
            }
            if (state.equals("HALF_OPEN")) {
                if (probes >= settings.halfOpenProbes()) {
                    return new CircuitDecision(false, state, 1000);
                }
                probes++;
                return new CircuitDecision(true, state, 0);
            }
            return new CircuitDecision(true, state, 0);
        }

        synchronized int record(CircuitSettings settings, boolean success, long now) {
            if (state.equals("HALF_OPEN")) {
                if (success) {
                    probesOk++;
                    if (probesOk >= settings.halfOpenProbes()) {
                        close();
                        return 0;
                    }
                    return 2;
                }
                open(now, settings);
                return 1;
            }
            if (state.equals("OPEN")) {
                return 1;
            }
            prune(now, settings.windowSeconds() * 1000L);
            if (success) {
                ok.addLast(now);
                failStreak = 0;
            } else {
                fail.addLast(now);
                failStreak++;
            }
            int total = ok.size() + fail.size();
            double rate = total == 0 ? 0 : (double) fail.size() / total;
            if (failStreak >= settings.consecutiveFailures()
                    || (total >= settings.minRequests() && rate > settings.errorRateThreshold())) {
                open(now, settings);
                return 1;
            }
            return 0;
        }

        private void open(long now, CircuitSettings settings) {
            state = "OPEN";
            openUntil = now + settings.openSeconds() * 1000L;
            probes = 0;
            probesOk = 0;
            failStreak = 0;
            ok.clear();
            fail.clear();
        }

        private void close() {
            state = "CLOSED";
            openUntil = 0;
            probes = 0;
            probesOk = 0;
            failStreak = 0;
            ok.clear();
            fail.clear();
        }

        private void prune(long now, long windowMillis) {
            long windowStart = now - windowMillis;
            while (!ok.isEmpty() && ok.peekFirst() < windowStart) {
                ok.removeFirst();
            }
            while (!fail.isEmpty() && fail.peekFirst() < windowStart) {
                fail.removeFirst();
            }
        }
    }
}
