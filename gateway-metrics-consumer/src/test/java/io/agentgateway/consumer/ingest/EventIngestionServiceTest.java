package io.agentgateway.consumer.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.metrics.ConsumerMetrics;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.AnalyticsStoreException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the Kafka payload path and counter semantics, with the store
 * mocked. verifies JSON string messages are parsed with the injected ObjectMapper
 * (snake_case records), validated, stored, and that failures are counted and
 * surfaced.
 */
class EventIngestionServiceTest {

    private static final String USAGE_JSON = """
            {"event_id":"e-1","occurred_at":"2026-01-02T03:04:05.678Z","tenant_id":"t-1","key_id":"k-1",
             "agent_id":"a-1","model":"gpt-4o","route":"/v1/chat","method":"POST","path":"/v1/chat",
             "status":200,"stream":false,"input_tokens":10,"output_tokens":5,"total_tokens":15,
             "tool_calls":1,"ttft_ms":120,"duration_ms":1500,"trace_id":"tr-1","error_code":null,
             "degraded":false,"hitl":false}""";

    private static final String AUDIT_JSON = """
            {"event_id":"audit-1","occurred_at":"2026-01-02T03:04:05.678Z","tenant_id":"t-1","actor":"alice",
             "action":"key.rotate","resource_type":"api_key","resource_id":"key-1",
             "detail":"{\\"ip\\":\\"10.0.0.1\\",\\"note\\":\\"say \\\\\\"hi\\\\\\"\\\\nline2\\"}",
             "trace_id":"tr-a","severity":"HIGH"}""";

    private AnalyticsStore store;
    private SimpleMeterRegistry registry;
    private EventIngestionService service;

    @BeforeEach
    void setUp() {
        store = mock(AnalyticsStore.class);
        registry = new SimpleMeterRegistry();
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        service = new EventIngestionService(store, new EventValidator(), new ConsumerMetrics(registry), objectMapper);
    }

    @Test
    void consumesUsageJsonPayloadFromKafka() {
        when(store.saveUsage(any())).thenReturn(true);

        service.ingestUsagePayload(USAGE_JSON);

        ArgumentCaptor<UsageEvent> captor = ArgumentCaptor.forClass(UsageEvent.class);
        verify(store).saveUsage(captor.capture());
        UsageEvent event = captor.getValue();
        assertThat(event.eventId()).isEqualTo("e-1");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-01-02T03:04:05.678Z"));
        assertThat(event.tenantId()).isEqualTo("t-1");
        assertThat(event.keyId()).isEqualTo("k-1");
        assertThat(event.agentId()).isEqualTo("a-1");
        assertThat(event.model()).isEqualTo("gpt-4o");
        assertThat(event.route()).isEqualTo("/v1/chat");
        assertThat(event.method()).isEqualTo("POST");
        assertThat(event.path()).isEqualTo("/v1/chat");
        assertThat(event.status()).isEqualTo(200);
        assertThat(event.stream()).isFalse();
        assertThat(event.inputTokens()).isEqualTo(10L);
        assertThat(event.outputTokens()).isEqualTo(5L);
        assertThat(event.totalTokens()).isEqualTo(15L);
        assertThat(event.toolCalls()).isEqualTo(1);
        assertThat(event.ttftMs()).isEqualTo(120L);
        assertThat(event.durationMs()).isEqualTo(1500L);
        assertThat(event.traceId()).isEqualTo("tr-1");
        assertThat(event.errorCode()).isNull();
        assertThat(event.degraded()).isFalse();
        assertThat(event.hitl()).isFalse();

        assertThat(counter("agent_gateway.consumer.usage.events")).isEqualTo(1.0);
        assertThat(tokenCounter("input")).isEqualTo(10.0);
        assertThat(tokenCounter("output")).isEqualTo(5.0);
        assertThat(counter("agent_gateway.consumer.ingest.failures")).isZero();
        assertThat(counter("agent_gateway.consumer.store.failures")).isZero();
    }

    @Test
    void consumesAuditJsonPayloadFromKafka() {
        when(store.saveAudit(any())).thenReturn(true);

        service.ingestAuditPayload(AUDIT_JSON);

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(store).saveAudit(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.eventId()).isEqualTo("audit-1");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-01-02T03:04:05.678Z"));
        assertThat(event.tenantId()).isEqualTo("t-1");
        assertThat(event.actor()).isEqualTo("alice");
        assertThat(event.action()).isEqualTo("key.rotate");
        assertThat(event.resourceType()).isEqualTo("api_key");
        assertThat(event.resourceId()).isEqualTo("key-1");
        assertThat(event.detail()).isEqualTo("{\"ip\":\"10.0.0.1\",\"note\":\"say \\\"hi\\\"\\nline2\"}");
        assertThat(event.traceId()).isEqualTo("tr-a");
        assertThat(event.severity()).isEqualTo("HIGH");
        assertThat(counter("agent_gateway.consumer.audit.events")).isEqualTo(1.0);
    }

    @Test
    void malformedJsonPayloadCountsIngestFailureAndDoesNotTouchStore() {
        assertThatThrownBy(() -> service.ingestUsagePayload("{not-json"))
                .isInstanceOf(EventValidationException.class)
                .hasMessageContaining("Malformed usage event JSON");
        verifyNoInteractions(store);
        assertThat(counter("agent_gateway.consumer.ingest.failures")).isEqualTo(1.0);
        assertThat(counter("agent_gateway.consumer.usage.events")).isZero();

        assertThatThrownBy(() -> service.ingestAuditPayload("   "))
                .isInstanceOf(EventValidationException.class)
                .hasMessageContaining("Empty audit event payload");
        assertThat(counter("agent_gateway.consumer.ingest.failures")).isEqualTo(2.0);
        verify(store, never()).saveAudit(any());
    }

    @Test
    void invalidEventCountsIngestFailureAndIsNotStored() {
        String missingTenant = "{\"event_id\":\"e-1\",\"occurred_at\":\"2026-01-02T03:04:05Z\"}";
        assertThatThrownBy(() -> service.ingestUsagePayload(missingTenant))
                .isInstanceOf(EventValidationException.class)
                .hasMessageContaining("tenant_id is required");
        verifyNoInteractions(store);
        assertThat(counter("agent_gateway.consumer.ingest.failures")).isEqualTo(1.0);
        assertThat(counter("agent_gateway.consumer.usage.events")).isZero();
    }

    @Test
    void storeFailureIsCountedAndRethrown() {
        when(store.saveUsage(any())).thenThrow(new AnalyticsStoreException("clickhouse down"));

        assertThatThrownBy(() -> service.ingestUsagePayload(USAGE_JSON))
                .isInstanceOf(AnalyticsStoreException.class)
                .hasMessage("clickhouse down");
        assertThat(counter("agent_gateway.consumer.store.failures")).isEqualTo(1.0);
        assertThat(counter("agent_gateway.consumer.ingest.failures")).isZero();
        assertThat(counter("agent_gateway.consumer.usage.events")).isZero();
    }

    @Test
    void duplicateIsAcceptedCountedButDoesNotAddTokens() {
        when(store.saveUsage(any())).thenReturn(false);
        when(store.saveAudit(any())).thenReturn(false);

        service.ingestUsagePayload(USAGE_JSON);
        service.ingestAuditPayload(AUDIT_JSON);

        assertThat(counter("agent_gateway.consumer.usage.events")).isEqualTo(1.0);
        assertThat(counter("agent_gateway.consumer.audit.events")).isEqualTo(1.0);
        assertThat(counter("agent_gateway.consumer.duplicates")).isEqualTo(2.0);
        assertThat(tokenCounter("input")).isZero();
        assertThat(tokenCounter("output")).isZero();
        assertThat(tokenCounter("total")).isZero();
    }

    private double counter(String name) {
        return registry.get(name).counter().count();
    }

    private double tokenCounter(String direction) {
        return registry.get("agent_gateway.consumer.tokens").tag("direction", direction).counter().count();
    }
}
