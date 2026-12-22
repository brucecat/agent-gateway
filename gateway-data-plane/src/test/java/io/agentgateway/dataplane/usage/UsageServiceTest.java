package io.agentgateway.dataplane.usage;

import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantConfig;
import io.agentgateway.common.model.TenantStatus;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.circuit.CircuitBreakerService;
import io.agentgateway.dataplane.events.EventPublisher;
import io.agentgateway.dataplane.metrics.GatewayMetrics;
import io.agentgateway.dataplane.quota.QuotaAdmission;
import io.agentgateway.dataplane.quota.QuotaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Instant;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UsageServiceTest {

    @Mock
    private GatewayMetrics metrics;
    @Mock
    private EventPublisher publisher;
    @Mock
    private QuotaService quotaService;
    @Mock
    private CircuitBreakerService circuitBreakerService;

    private UsageService service;

    @BeforeEach
    void setUp() {
        service = new UsageService(metrics, publisher, quotaService, circuitBreakerService);
        when(publisher.publishUsage(any())).thenReturn(Mono.empty());
        when(quotaService.settle(any(), anyLong())).thenReturn(Mono.empty());
        when(quotaService.release(any())).thenReturn(Mono.empty());
        when(circuitBreakerService.recordTenant(any(), anyBoolean())).thenReturn(Mono.empty());
    }

    @Test
    void successRecordsMetricsPublishesUsageSettlesQuotaAndIsIdempotent() {
        AuthContext auth = auth();
        RequestTracker tracker = tracker(auth);
        QuotaAdmission admission = admission();
        tracker.setAdmission(admission);
        tracker.setTenantCircuitProbeAllowed(true);

        service.success(tracker, 200, 5, 7, 1, 123L, false, false).block();
        service.success(tracker, 200, 5, 7, 1, 123L, false, false).block();

        verify(metrics, times(1)).recordRequest(eq("t-usage"), eq("support-bot"), eq("gpt-4o-mini"),
                eq("agent:support-bot:1"), eq("POST"), eq("/v1/agent/run"), eq(200), anyLong(), isNull());
        verify(metrics, times(1)).recordTtft("t-usage", "support-bot", "gpt-4o-mini", "agent:support-bot:1", 123L);
        verify(metrics, times(1)).recordTokens("t-usage", "support-bot", "gpt-4o-mini", 5, 7);
        verify(metrics, times(1)).recordStreamClosed("t-usage");
        verify(quotaService, times(1)).settle(admission, 12);
        verify(circuitBreakerService, times(1)).recordTenant(auth, true);
        ArgumentCaptor<UsageEvent> captor = ArgumentCaptor.forClass(UsageEvent.class);
        verify(publisher, times(1)).publishUsage(captor.capture());
        UsageEvent event = captor.getValue();
        assertThat(event.tenantId()).isEqualTo("t-usage");
        assertThat(event.agentId()).isEqualTo("support-bot");
        assertThat(event.status()).isEqualTo(200);
        assertThat(event.inputTokens()).isEqualTo(5);
        assertThat(event.outputTokens()).isEqualTo(7);
        assertThat(event.totalTokens()).isEqualTo(12);
        assertThat(event.toolCalls()).isEqualTo(1);
        assertThat(event.ttftMs()).isEqualTo(123L);
        assertThat(event.errorCode()).isNull();
        assertThat(event.stream()).isTrue();
    }

    @Test
    void claimedTrackerFinalizationStillSettlesAndPublishes() {
        AuthContext auth = auth();
        RequestTracker tracker = tracker(auth);
        QuotaAdmission admission = admission();
        tracker.setAdmission(admission);
        tracker.setTenantCircuitProbeAllowed(true);
        assertThat(tracker.claimFinalization()).isTrue();

        service.successOnClaimed(tracker, 200, 3, 4, 0, 10L, false, false).block();

        verify(quotaService, times(1)).settle(admission, 7);
        verify(publisher, times(1)).publishUsage(any());
        verify(circuitBreakerService, times(1)).recordTenant(auth, true);
    }

    @Test
    void failureReleasesQuotaAndRecordsUpstreamCircuitFailure() {
        AuthContext auth = auth();
        RequestTracker tracker = tracker(auth);
        QuotaAdmission admission = admission();
        tracker.setAdmission(admission);
        tracker.setTenantCircuitProbeAllowed(true);

        service.failure(tracker, 502, "UPSTREAM_ERROR", 0, 0, 0, null, false, false, true).block();

        verify(quotaService, times(1)).release(admission);
        verify(quotaService, never()).settle(any(), anyLong());
        verify(circuitBreakerService, times(1)).recordTenant(auth, false);
        ArgumentCaptor<UsageEvent> captor = ArgumentCaptor.forClass(UsageEvent.class);
        verify(publisher).publishUsage(captor.capture());
        assertThat(captor.getValue().status()).isEqualTo(502);
        assertThat(captor.getValue().errorCode()).isEqualTo("UPSTREAM_ERROR");
        assertThat(captor.getValue().totalTokens()).isZero();
    }

    @Test
    void quotaCleanupOutlivesTheResponseSubscription() {
        AuthContext auth = auth();
        RequestTracker tracker = tracker(auth);
        QuotaAdmission admission = admission();
        tracker.setAdmission(admission);
        tracker.setTenantCircuitProbeAllowed(true);
        Sinks.One<Void> slowCleanup = Sinks.one();
        when(quotaService.settle(any(), anyLong())).thenReturn(slowCleanup.asMono());

        // Without detached cleanup this block would wait for the never-completing sink.
        service.success(tracker, 200, 3, 4, 0, 10L, false, false).block(Duration.ofSeconds(1));
        verify(quotaService, times(1)).settle(admission, 7);

        // Completing the independent cleanup must still record the circuit result.
        slowCleanup.tryEmitEmpty();
        verify(circuitBreakerService, timeout(1000)).recordTenant(auth, true);
    }

    private static AuthContext auth() {
        PolicyConfig policy = new PolicyConfig();
        TenantConfig tenant = new TenantConfig("t-usage", "Usage Test", TenantStatus.ACTIVE, "free", policy,
                Set.of("support-bot"), Set.of(), Set.of("gpt-4o-mini"), Map.of("support-bot", Set.of()));
        return new AuthContext("t-usage", "Usage Test", 7L, "key", "ak_test", tenant, Set.of(), Set.of(), Set.of(),
                null, "127.0.0.1", 0, Instant.now());
    }

    private static RequestTracker tracker(AuthContext auth) {
        RequestTracker tracker = new RequestTracker("trace-usage", "00-11111111111111111111111111111111-2222222222222222-01",
                "req-usage", System.nanoTime(), "POST", "/v1/agent/run");
        tracker.setAuth(auth);
        tracker.setStream(true);
        tracker.setStreamOpened(true);
        tracker.setAgentId("support-bot");
        tracker.setModel("gpt-4o-mini");
        tracker.setRoute("agent:support-bot:1");
        return tracker;
    }

    private static QuotaAdmission admission() {
        return new QuotaAdmission("t-usage", "20261222", "req-usage", "tenant:{t-usage}:req:daily:20261222",
                "tenant:{t-usage}:token:daily:20261222", "tenant:{t-usage}:sse:conn", "req-usage", 10, true);
    }
}
