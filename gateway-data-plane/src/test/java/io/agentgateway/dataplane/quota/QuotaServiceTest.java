package io.agentgateway.dataplane.quota;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantConfig;
import io.agentgateway.common.model.TenantStatus;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.config.DataPlaneProperties;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.support.GatewayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuotaServiceTest {

    private final InMemoryQuotaStore store = new InMemoryQuotaStore();
    private final QuotaService service = new QuotaService(store, new GatewayMetrics(new SimpleMeterRegistry()),
            new DataPlaneProperties());

    @Test
    void reservesSettlesAndReleasesTokenLeases() {
        AuthContext auth = auth(policy(0, 2, 100, 1, false));
        QuotaAdmission first = service.admit(auth, "r1", 60, false, true, true).block();
        assertThat(first.reservedTokens()).isEqualTo(60);
        service.settle(first, 20).block();
        QuotaInfo afterSettle = service.info(auth).block();
        assertThat(afterSettle.dailyRequestUsed()).isEqualTo(1);
        assertThat(afterSettle.dailyTokenUsed()).isEqualTo(20);
        assertThat(afterSettle.dailyTokenReserved()).isZero();

        QuotaAdmission second = service.admit(auth, "r2", 60, true, true, true).block();
        assertThat(second.connectionId()).isEqualTo("r2");
        QuotaInfo whileOpen = service.info(auth).block();
        assertThat(whileOpen.dailyRequestUsed()).isEqualTo(2);
        assertThat(whileOpen.dailyTokenReserved()).isEqualTo(60);
        assertThat(whileOpen.activeSseConnections()).isEqualTo(1);

        service.release(second).block();
        QuotaInfo afterRelease = service.info(auth).block();
        assertThat(afterRelease.dailyRequestUsed()).isEqualTo(1);
        assertThat(afterRelease.dailyTokenReserved()).isZero();
        assertThat(afterRelease.activeSseConnections()).isZero();
    }

    @Test
    void enforcesQpsAndStreamingConnectionLimits() {
        AuthContext qpsAuth = auth(policy(1, 100, 100_000, 100, false));
        service.admit(qpsAuth, "q1", 10, false, true, true).block();
        assertThatThrownBy(() -> service.admit(qpsAuth, "q2", 10, false, true, true).block())
                .isInstanceOf(GatewayException.class)
                .satisfies(error -> assertThat(((GatewayException) error).getCode())
                        .isEqualTo(GatewayErrorCodes.RATE_LIMITED));

        AuthContext streamAuth = auth(policy(0, 100, 100_000, 1, false));
        QuotaAdmission first = service.admit(streamAuth, "s1", 10, true, true, true).block();
        assertThatThrownBy(() -> service.admit(streamAuth, "s2", 10, true, true, true).block())
                .isInstanceOf(GatewayException.class)
                .satisfies(error -> assertThat(((GatewayException) error).getCode())
                        .isEqualTo(GatewayErrorCodes.SSE_CONNECTION_LIMIT_EXCEEDED));
        service.release(first).block();
        assertThat(service.admit(streamAuth, "s2", 10, true, true, true).block()).isNotNull();
    }

    @Test
    void queueModeWaitsAndThenAdmits() {
        AuthContext auth = auth(policy(1, 100, 100_000, 100, true));
        service.admit(auth, "queue-1", 10, false, true, true).block();
        long started = System.nanoTime();
        QuotaAdmission second = service.admit(auth, "queue-2", 10, false, true, true).block();
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
        assertThat(second).isNotNull();
        assertThat(elapsedMillis).isGreaterThanOrEqualTo(500);
    }

    private static PolicyConfig policy(int qps, long requests, long tokens, int sse, boolean queue) {
        PolicyConfig policy = new PolicyConfig();
        policy.setQpsLimit(qps);
        policy.setDailyRequestLimit(requests);
        policy.setDailyTokenLimit(tokens);
        policy.setMaxSseConnections(sse);
        policy.setQueueOnRateLimit(queue);
        policy.setQueueMaxWaitMs(2500);
        return policy;
    }

    private static AuthContext auth(PolicyConfig policy) {
        TenantConfig tenant = new TenantConfig("t-quota", "Quota Test", TenantStatus.ACTIVE, "free", policy,
                Set.of(), Set.of(), Set.of(), Map.of());
        return new AuthContext("t-quota", "Quota Test", 1L, "key", "ak_test", tenant, Set.of(), Set.of(), Set.of(),
                null, "127.0.0.1", 0, Instant.now());
    }
}
