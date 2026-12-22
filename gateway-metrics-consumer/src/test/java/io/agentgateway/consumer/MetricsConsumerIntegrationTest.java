package io.agentgateway.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.kafka.EventKafkaListeners;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.H2AnalyticsStore;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end tests over a random port with H2 (in-memory) and Kafka disabled.
 * Token defaults from application.yml are overridden so the tests also prove
 * that credentials are read from configuration rather than hard-coded.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "gateway.internal-token=it-internal-token",
                "gateway.admin-token=it-admin-token"
        })
@ActiveProfiles("test")
@AutoConfigureObservability
class MetricsConsumerIntegrationTest {

    private static final String INTERNAL_TOKEN = "it-internal-token";
    private static final String ADMIN_TOKEN = "it-admin-token";

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private AnalyticsStore analyticsStore;

    // ---------------------------------------------------------------- auth

    @Test
    void internalIngestRequiresConfiguredInternalToken() throws Exception {
        UsageEvent usage = sampleUsage("evt-auth-" + UUID.randomUUID(), "tenant-auth", Instant.now(), 200, 1, 1, 2);
        String body = objectMapper.writeValueAsString(usage);

        ResponseEntity<String> noToken = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders()), String.class);
        assertUnauthorized(noToken);

        ResponseEntity<String> wrongToken = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>(body, headersWith("X-Internal-Token", "not-the-token")), String.class);
        assertUnauthorized(wrongToken);

        ResponseEntity<String> auditNoToken = rest.exchange("/internal/v1/events/audit", HttpMethod.POST,
                new HttpEntity<>("{}", jsonHeaders()), String.class);
        assertUnauthorized(auditNoToken);

        // The default token from the task contract must NOT work here because the
        // configured token is different.
        ResponseEntity<String> defaultToken = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>(body, headersWith("X-Internal-Token", "dev-internal-token")), String.class);
        assertUnauthorized(defaultToken);
    }

    @Test
    void analyticsEndpointsRequireConfiguredAdminToken() {
        ResponseEntity<String> noToken = rest.getForEntity("/analytics/v1/usage/summary", String.class);
        assertUnauthorized(noToken);

        ResponseEntity<String> wrongToken = rest.exchange("/analytics/v1/audit/recent", HttpMethod.GET,
                new HttpEntity<>(headersWith("X-Admin-Token", "nope")), String.class);
        assertUnauthorized(wrongToken);

        // Internal token is not accepted on the admin boundary.
        ResponseEntity<String> internalTokenOnAdmin = rest.exchange("/analytics/v1/usage/recent", HttpMethod.GET,
                new HttpEntity<>(headersWith("X-Internal-Token", INTERNAL_TOKEN)), String.class);
        assertUnauthorized(internalTokenOnAdmin);

        // Admin token is not accepted on the ingest boundary.
        ResponseEntity<String> adminTokenOnInternal = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>("{}", headersWith("X-Admin-Token", ADMIN_TOKEN)), String.class);
        assertUnauthorized(adminTokenOnInternal);

        ResponseEntity<String> accepted = rest.exchange("/analytics/v1/usage/summary",
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void assertUnauthorized(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        JsonNode error = readJson(response.getBody()).path("error");
        assertThat(error.path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(error.path("message").asText()).isNotBlank();
    }

    // -------------------------------------------------------------- ingest

    @Test
    void ingestUsageIsAcceptedAndIdempotent() throws Exception {
        String tenant = "tenant-idem-" + UUID.randomUUID();
        Instant now = Instant.now();
        Instant from = now.minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        Instant to = now.plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        UsageEvent event = new UsageEvent(
                "evt-idem-" + UUID.randomUUID(), now.minus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS),
                tenant, "key-1", "agent-1", "gpt-4o-mini", "/v1/chat/completions", "POST", "/v1/chat/completions",
                200, true, 100, 50, 150, 2, 120L, 1500L, "trace-1", null, false, false);

        ResponseEntity<String> first = postUsage(event, internalHeaders());
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode accepted = readJson(first.getBody());
        assertThat(accepted.path("accepted").asBoolean()).isTrue();
        assertThat(accepted.path("event_id").asText()).isEqualTo(event.eventId());

        // Same eventId again: still accepted, but not stored twice.
        ResponseEntity<String> duplicate = postUsage(event, internalHeaders());
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(readJson(duplicate.getBody()).path("event_id").asText()).isEqualTo(event.eventId());

        JsonNode summary = getSummary(tenant + "&from=" + from + "&to=" + to);
        assertThat(summary.path("tenant_id").asText()).isEqualTo(tenant);
        assertThat(Instant.parse(summary.path("from").asText())).isEqualTo(from);
        assertThat(Instant.parse(summary.path("to").asText())).isEqualTo(to);
        assertThat(summary.path("requests").asLong()).isEqualTo(1L);
        assertThat(summary.path("success_requests").asLong()).isEqualTo(1L);
        assertThat(summary.path("error_requests").asLong()).isEqualTo(0L);
        assertThat(summary.path("input_tokens").asLong()).isEqualTo(100L);
        assertThat(summary.path("output_tokens").asLong()).isEqualTo(50L);
        assertThat(summary.path("total_tokens").asLong()).isEqualTo(150L);
        assertThat(summary.path("tool_calls").asLong()).isEqualTo(2L);
        assertThat(summary.path("avg_duration_ms").asDouble()).isEqualTo(1500.0);
        assertThat(summary.path("avg_ttft_ms").asDouble()).isEqualTo(120.0);
        assertThat(summary.path("by_status").path("200").asLong()).isEqualTo(1L);

        // Recent events return the event in the same snake_case shape.
        JsonNode recent = getRecentUsage("?tenant_id=" + tenant + "&limit=10");
        assertThat(recent.isArray()).isTrue();
        assertThat(recent.size()).isEqualTo(1);
        JsonNode item = recent.get(0);
        assertThat(item.path("event_id").asText()).isEqualTo(event.eventId());
        assertThat(Instant.parse(item.path("occurred_at").asText())).isEqualTo(event.occurredAt());
        assertThat(item.path("tenant_id").asText()).isEqualTo(tenant);
        assertThat(item.path("key_id").asText()).isEqualTo("key-1");
        assertThat(item.path("agent_id").asText()).isEqualTo("agent-1");
        assertThat(item.path("model").asText()).isEqualTo("gpt-4o-mini");
        assertThat(item.path("route").asText()).isEqualTo("/v1/chat/completions");
        assertThat(item.path("method").asText()).isEqualTo("POST");
        assertThat(item.path("path").asText()).isEqualTo("/v1/chat/completions");
        assertThat(item.path("status").asInt()).isEqualTo(200);
        assertThat(item.path("stream").asBoolean()).isTrue();
        assertThat(item.path("input_tokens").asLong()).isEqualTo(100L);
        assertThat(item.path("output_tokens").asLong()).isEqualTo(50L);
        assertThat(item.path("total_tokens").asLong()).isEqualTo(150L);
        assertThat(item.path("tool_calls").asInt()).isEqualTo(2);
        assertThat(item.path("ttft_ms").asLong()).isEqualTo(120L);
        assertThat(item.path("duration_ms").asLong()).isEqualTo(1500L);
        assertThat(item.path("trace_id").asText()).isEqualTo("trace-1");
        assertThat(item.path("error_code").isNull()).isTrue();
        assertThat(item.path("degraded").asBoolean()).isFalse();
        assertThat(item.path("hitl").asBoolean()).isFalse();
    }

    @Test
    void invalidEventsAndMalformedBodiesAreRejectedWith400() throws Exception {
        ResponseEntity<String> missingFields = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>("{\"event_id\":\"only-id\"}", internalHeaders()), String.class);
        assertThat(missingFields.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        JsonNode missingError = readJson(missingFields.getBody()).path("error");
        assertThat(missingError.path("code").asText()).isEqualTo("INVALID_EVENT");
        assertThat(missingError.path("message").asText()).contains("occurred_at").contains("tenant_id");

        ResponseEntity<String> malformed = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>("{not-json", internalHeaders()), String.class);
        assertThat(malformed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(malformed.getBody()).path("error").path("code").asText()).isEqualTo("MALFORMED_JSON");

        ResponseEntity<String> emptyBody = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>("", internalHeaders()), String.class);
        assertThat(emptyBody.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(emptyBody.getBody()).path("error").path("code").asText()).isEqualTo("MALFORMED_JSON");

        UsageEvent negative = new UsageEvent("evt-neg", Instant.now(), "tenant-neg", null, null, null, null,
                null, null, 200, false, -1, 0, 0, 0, null, 1, null, null, false, false);
        ResponseEntity<String> negativeResponse = postUsage(negative, internalHeaders());
        assertThat(negativeResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(negativeResponse.getBody()).path("error").path("code").asText()).isEqualTo("INVALID_EVENT");

        // Usage id with missing tenant but with occurred_at still invalid.
        String noTenant = "{\"event_id\":\"e-1\",\"occurred_at\":\"2026-01-01T00:00:00Z\"}";
        ResponseEntity<String> noTenantResponse = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>(noTenant, internalHeaders()), String.class);
        assertThat(noTenantResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(noTenantResponse.getBody()).path("error").path("message").asText()).contains("tenant_id");

        // Audit events require an action.
        AuditEvent noAction = new AuditEvent("audit-no-action", Instant.now(), "tenant-x", "actor", null, "key",
                "key-1", "detail", "trace", "LOW");
        ResponseEntity<String> auditResponse = rest.exchange("/internal/v1/events/audit", HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(noAction), internalHeaders()), String.class);
        assertThat(auditResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(auditResponse.getBody()).path("error").path("message").asText()).contains("action");

        // Invalid query parameters fail with a clear 400 as well.
        ResponseEntity<String> badFrom = rest.exchange("/analytics/v1/usage/summary?from=not-an-instant",
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(badFrom.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(badFrom.getBody()).path("error").path("code").asText()).isEqualTo("INVALID_EVENT");

        ResponseEntity<String> invertedRange = rest.exchange(
                "/analytics/v1/usage/summary?from=2026-01-02T00:00:00Z&to=2026-01-01T00:00:00Z",
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(invertedRange.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> zeroLimit = rest.exchange("/analytics/v1/usage/recent?limit=0",
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(zeroLimit.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> nonNumericLimit = rest.exchange("/analytics/v1/usage/recent?limit=abc",
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(nonNumericLimit.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(nonNumericLimit.getBody()).path("error").path("code").asText()).isEqualTo("BAD_REQUEST");
    }

    // ------------------------------------------------------------- summary

    @Test
    void summaryAppliesTenantTimeRangeAndErrorDefinition() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String tenantA = "tenant-a-" + UUID.randomUUID();
        String tenantB = "tenant-b-" + UUID.randomUUID();

        UsageEvent a1 = new UsageEvent("a1-" + UUID.randomUUID(), now.minus(3, ChronoUnit.HOURS), tenantA,
                "k", "a", "m", "/r", "POST", "/r", 200, false, 10, 10, 20, 1, 50L, 100L, "t1", null, false, false);
        UsageEvent a2 = new UsageEvent("a2-" + UUID.randomUUID(), now.minus(2, ChronoUnit.HOURS), tenantA,
                "k", "a", "m", "/r", "POST", "/r", 500, false, 5, 0, 5, 0, null, 300L, "t2", "UPSTREAM_ERROR",
                false, false);
        UsageEvent a3 = new UsageEvent("a3-" + UUID.randomUUID(), now.minus(1, ChronoUnit.HOURS), tenantA,
                "k", "a", "m", "/r", "POST", "/r", 429, true, 0, 0, 0, 0, 100L, 200L, "t3", null, false, false);
        // Tenant B: status 200 with a non-empty error_code still counts as an error request.
        UsageEvent b1 = new UsageEvent("b1-" + UUID.randomUUID(), now.minus(30, ChronoUnit.MINUTES), tenantB,
                "k", "a", "m", "/r", "POST", "/r", 200, false, 1000, 0, 1000, 0, 10L, 10L, "t4", null, false, false);
        UsageEvent b2 = new UsageEvent("b2-" + UUID.randomUUID(), now.minus(20, ChronoUnit.MINUTES), tenantB,
                "k", "a", "m", "/r", "POST", "/r", 200, false, 0, 0, 0, 0, 20L, 20L, "t5", "DEGRADED_BUT_OK",
                true, false);
        for (UsageEvent event : new UsageEvent[]{a1, a2, a3, b1, b2}) {
            assertThat(postUsage(event, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }

        Instant from = now.minus(5, ChronoUnit.HOURS);
        Instant to = now.plus(1, ChronoUnit.HOURS);
        JsonNode summaryA = getSummary(tenantA + "&from=" + from + "&to=" + to);
        assertThat(summaryA.path("requests").asLong()).isEqualTo(3L);
        assertThat(summaryA.path("success_requests").asLong()).isEqualTo(1L);
        assertThat(summaryA.path("error_requests").asLong()).isEqualTo(2L);
        assertThat(summaryA.path("input_tokens").asLong()).isEqualTo(15L);
        assertThat(summaryA.path("output_tokens").asLong()).isEqualTo(10L);
        assertThat(summaryA.path("total_tokens").asLong()).isEqualTo(25L);
        assertThat(summaryA.path("tool_calls").asLong()).isEqualTo(1L);
        assertThat(summaryA.path("avg_duration_ms").asDouble()).isEqualTo(200.0);
        assertThat(summaryA.path("avg_ttft_ms").asDouble()).isEqualTo(75.0);
        assertThat(summaryA.path("by_status").path("200").asLong()).isEqualTo(1L);
        assertThat(summaryA.path("by_status").path("429").asLong()).isEqualTo(1L);
        assertThat(summaryA.path("by_status").path("500").asLong()).isEqualTo(1L);

        JsonNode summaryB = getSummary(tenantB + "&from=" + from + "&to=" + to);
        assertThat(summaryB.path("requests").asLong()).isEqualTo(2L);
        assertThat(summaryB.path("success_requests").asLong()).isEqualTo(1L);
        assertThat(summaryB.path("error_requests").asLong()).isEqualTo(1L);
        assertThat(summaryB.path("input_tokens").asLong()).isEqualTo(1000L);

        // Half-open [from, to): to = now-2.5h excludes a2 (now-2h) and a3 (now-1h).
        JsonNode earlyOnly = getSummary(tenantA + "&from=" + now.minus(5, ChronoUnit.HOURS)
                + "&to=" + now.minus(150, ChronoUnit.MINUTES));
        assertThat(earlyOnly.path("requests").asLong()).isEqualTo(1L);
        assertThat(earlyOnly.path("success_requests").asLong()).isEqualTo(1L);

        // from = now-2.5h keeps a2 and a3 only.
        JsonNode noFrom = getSummary(tenantA + "&from=" + now.minus(150, ChronoUnit.MINUTES) + "&to=" + to);
        assertThat(noFrom.path("requests").asLong()).isEqualTo(2L);
        assertThat(noFrom.path("error_requests").asLong()).isEqualTo(2L);
        assertThat(noFrom.path("avg_ttft_ms").asDouble()).isEqualTo(100.0);
    }

    @Test
    void summaryDefaultsToLast24HoursAndEchoesEffectiveRange() throws Exception {
        String tenant = "tenant-window-" + UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        UsageEvent oldEvent = sampleUsage("old-" + UUID.randomUUID(), tenant, now.minus(48, ChronoUnit.HOURS),
                200, 999, 999, 1998);
        UsageEvent freshEvent = sampleUsage("fresh-" + UUID.randomUUID(), tenant, now.minus(1, ChronoUnit.HOURS),
                200, 7, 3, 10);
        assertThat(postUsage(oldEvent, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(postUsage(freshEvent, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        Instant before = Instant.now();
        ResponseEntity<String> response = rest.exchange("/analytics/v1/usage/summary?tenant_id=" + tenant,
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        Instant after = Instant.now();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode summary = readJson(response.getBody());

        assertThat(summary.path("requests").asLong()).isEqualTo(1L);
        assertThat(summary.path("input_tokens").asLong()).isEqualTo(7L);
        assertThat(summary.path("output_tokens").asLong()).isEqualTo(3L);
        Instant effectiveTo = Instant.parse(summary.path("to").asText());
        Instant effectiveFrom = Instant.parse(summary.path("from").asText());
        assertThat(effectiveTo).isBetween(before.minusSeconds(1), after.plusSeconds(1));
        assertThat(effectiveFrom).isEqualTo(effectiveTo.minus(24, ChronoUnit.HOURS));
        assertThat(summary.path("tenant_id").asText()).isEqualTo(tenant);

        // No events in range: zero counts, null averages, empty by_status.
        String emptyTenant = "tenant-empty-" + UUID.randomUUID();
        JsonNode empty = getSummary(emptyTenant + "&from=" + now.minus(1, ChronoUnit.HOURS) + "&to=" + now);
        assertThat(empty.path("requests").asLong()).isZero();
        assertThat(empty.path("success_requests").asLong()).isZero();
        assertThat(empty.path("error_requests").asLong()).isZero();
        assertThat(empty.path("input_tokens").asLong()).isZero();
        assertThat(empty.path("avg_duration_ms").isNull()).isTrue();
        assertThat(empty.path("avg_ttft_ms").isNull()).isTrue();
        assertThat(empty.path("by_status").isEmpty()).isTrue();
    }

    // -------------------------------------------------------------- recent

    @Test
    void recentUsageIsOrderedFilteredAndLimited() throws Exception {
        String tenant = "tenant-recent-" + UUID.randomUUID();
        String otherTenant = "tenant-other-" + UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        for (int i = 0; i < 3; i++) {
            UsageEvent event = sampleUsage("recent-" + i + "-" + UUID.randomUUID(), tenant,
                    now.minus(3 - i, ChronoUnit.HOURS), 200, i, i, 2L * i);
            assertThat(postUsage(event, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        UsageEvent other = sampleUsage("other-" + UUID.randomUUID(), otherTenant, now.minus(4, ChronoUnit.HOURS),
                200, 1, 1, 2);
        assertThat(postUsage(other, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        JsonNode limited = getRecentUsage("?tenant_id=" + tenant + "&limit=2");
        assertThat(limited.size()).isEqualTo(2);
        // Descending occurred_at: newest first.
        assertThat(Instant.parse(limited.get(0).path("occurred_at").asText()))
                .isAfter(Instant.parse(limited.get(1).path("occurred_at").asText()));
        assertThat(limited.get(0).path("input_tokens").asLong()).isEqualTo(2L);
        assertThat(limited.get(1).path("input_tokens").asLong()).isEqualTo(1L);

        JsonNode all = getRecentUsage("?tenant_id=" + tenant + "&limit=10");
        assertThat(all.size()).isEqualTo(3);
        for (JsonNode item : all) {
            assertThat(item.path("tenant_id").asText()).isEqualTo(tenant);
        }

        // Tenant filter is honoured (other tenant events are not returned).
        JsonNode otherOnly = getRecentUsage("?tenant_id=" + otherTenant + "&limit=10");
        assertThat(otherOnly.size()).isEqualTo(1);
        assertThat(otherOnly.get(0).path("event_id").asText()).isEqualTo(other.eventId());

        // limit is capped at 200.
        String bulkTenant = "tenant-bulk-" + UUID.randomUUID();
        Instant base = now.minus(1, ChronoUnit.DAYS);
        for (int i = 0; i < 205; i++) {
            analyticsStore.saveUsage(sampleUsage("bulk-" + i + "-" + UUID.randomUUID(), bulkTenant,
                    base.plusSeconds(i), 200, 1, 1, 2));
        }
        JsonNode bulk = getRecentUsage("?tenant_id=" + bulkTenant + "&limit=500");
        assertThat(bulk.size()).isEqualTo(200);
        assertThat(Instant.parse(bulk.get(0).path("occurred_at").asText()))
                .isEqualTo(base.plusSeconds(204));
    }

    // --------------------------------------------------------------- audit

    @Test
    void auditIngestQueryOrderAndIdempotency() throws Exception {
        String tenant = "tenant-audit-" + UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String detail = "{\"ip\":\"10.0.0.1\",\"note\":\"say \\\"hi\\\"\\nline2\",\"zh\":\"审计\"}";
        AuditEvent first = new AuditEvent("audit-1-" + UUID.randomUUID(), now.minus(5, ChronoUnit.MINUTES), tenant,
                "alice", "apikey.rotate", "api_key", "key-1", detail, "trace-a1", "HIGH");
        AuditEvent second = new AuditEvent("audit-2-" + UUID.randomUUID(), now.minus(1, ChronoUnit.MINUTES), tenant,
                "bob", "tenant.update", "tenant", tenant, null, "trace-a2", "LOW");

        for (AuditEvent event : new AuditEvent[]{first, first, second}) {
            ResponseEntity<String> response = postAudit(event, internalHeaders());
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            JsonNode body = readJson(response.getBody());
            assertThat(body.path("accepted").asBoolean()).isTrue();
            assertThat(body.path("event_id").asText()).isEqualTo(event.eventId());
        }

        JsonNode recent = getRecentAudit("?tenant_id=" + tenant + "&limit=10");
        assertThat(recent.isArray()).isTrue();
        // Duplicate first event is stored once; newest audit event comes first.
        assertThat(recent.size()).isEqualTo(2);
        assertThat(recent.get(0).path("event_id").asText()).isEqualTo(second.eventId());
        assertThat(recent.get(1).path("event_id").asText()).isEqualTo(first.eventId());

        JsonNode stored = recent.get(1);
        assertThat(Instant.parse(stored.path("occurred_at").asText())).isEqualTo(first.occurredAt());
        assertThat(stored.path("tenant_id").asText()).isEqualTo(tenant);
        assertThat(stored.path("actor").asText()).isEqualTo("alice");
        assertThat(stored.path("action").asText()).isEqualTo("apikey.rotate");
        assertThat(stored.path("resource_type").asText()).isEqualTo("api_key");
        assertThat(stored.path("resource_id").asText()).isEqualTo("key-1");
        assertThat(stored.path("detail").asText()).isEqualTo(detail);
        assertThat(stored.path("trace_id").asText()).isEqualTo("trace-a1");
        assertThat(stored.path("severity").asText()).isEqualTo("HIGH");
        assertThat(recent.get(0).path("detail").isNull()).isTrue();

        // Audit events do not leak into usage queries.
        JsonNode usageSummary = getSummary(tenant + "&from=" + now.minus(1, ChronoUnit.HOURS) + "&to=" + now);
        assertThat(usageSummary.path("requests").asLong()).isZero();
    }

    // ----------------------------------------------------------- actuator

    @Test
    void actuatorExposesHealthAndPrometheusWithoutAdminToken() throws Exception {
        ResponseEntity<String> health = rest.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(readJson(health.getBody()).path("status").asText()).isEqualTo("UP");

        ResponseEntity<String> info = rest.getForEntity("/actuator/info", String.class);
        assertThat(info.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> prometheus = rest.getForEntity("/actuator/prometheus", String.class);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getHeaders().getContentType()).isNotNull();
        assertThat(prometheus.getHeaders().getContentType().toString()).contains("text/plain");
        String body = prometheus.getBody();
        assertThat(body).isNotNull();
        assertThat(body)
                .contains("agent_gateway_consumer_usage_events_total")
                .contains("agent_gateway_consumer_audit_events_total")
                .contains("agent_gateway_consumer_tokens_total{direction=\"input\"}")
                .contains("agent_gateway_consumer_tokens_total{direction=\"output\"}")
                .contains("agent_gateway_consumer_tokens_total{direction=\"total\"}")
                .contains("agent_gateway_consumer_store_failures_total")
                .contains("agent_gateway_consumer_ingest_failures_total");
    }

    @Test
    void recordCounterIncrementsForIngestAndDuplicateTokenGuard() throws Exception {
        String beforeProm = rest.getForEntity("/actuator/prometheus", String.class).getBody();
        double inputBefore = metricValue(beforeProm, "agent_gateway_consumer_tokens_total{direction=\"input\"}");
        double outputBefore = metricValue(beforeProm, "agent_gateway_consumer_tokens_total{direction=\"output\"}");
        double usageBefore = metricValue(beforeProm, "agent_gateway_consumer_usage_events_total");
        double auditBefore = metricValue(beforeProm, "agent_gateway_consumer_audit_events_total");

        String tenant = "tenant-metrics-" + UUID.randomUUID();
        UsageEvent usage = sampleUsage("metrics-" + UUID.randomUUID(), tenant, Instant.now(), 200, 11, 4, 15);
        // Send the same event twice: accepted twice, token counters advance once.
        assertThat(postUsage(usage, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(postUsage(usage, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        AuditEvent audit = new AuditEvent("metrics-audit-" + UUID.randomUUID(), Instant.now(), tenant, "actor",
                "login", "session", "s-1", null, "trace-m", "INFO");
        assertThat(postAudit(audit, internalHeaders()).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        String afterProm = rest.getForEntity("/actuator/prometheus", String.class).getBody();
        assertThat(metricValue(afterProm, "agent_gateway_consumer_tokens_total{direction=\"input\"}"))
                .isEqualTo(inputBefore + 11.0);
        assertThat(metricValue(afterProm, "agent_gateway_consumer_tokens_total{direction=\"output\"}"))
                .isEqualTo(outputBefore + 4.0);
        assertThat(metricValue(afterProm, "agent_gateway_consumer_usage_events_total"))
                .isEqualTo(usageBefore + 2.0);
        assertThat(metricValue(afterProm, "agent_gateway_consumer_audit_events_total"))
                .isEqualTo(auditBefore + 1.0);
    }

    // ---------------------------------------------------------------- kafka

    @Test
    void kafkaBeansAreAbsentWhenKafkaIsDisabled() {
        assertThat(context.getBeansOfType(EventKafkaListeners.class)).isEmpty();
        assertThat(context.getBeansOfType(NewTopic.class)).isEmpty();
        assertThat(context.getBeansOfType(io.agentgateway.consumer.config.KafkaTopicConfiguration.class)).isEmpty();
        assertThat(context.getBean(AnalyticsStore.class)).isInstanceOf(H2AnalyticsStore.class);
    }

    // -------------------------------------------------------------- helpers

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private HttpHeaders headersWith(String name, String value) {
        HttpHeaders headers = jsonHeaders();
        headers.set(name, value);
        return headers;
    }

    private HttpHeaders internalHeaders() {
        return headersWith("X-Internal-Token", INTERNAL_TOKEN);
    }

    private HttpHeaders adminHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Admin-Token", ADMIN_TOKEN);
        return headers;
    }

    private ResponseEntity<String> postUsage(UsageEvent event, HttpHeaders headers) throws Exception {
        return rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(event), headers), String.class);
    }

    private ResponseEntity<String> postAudit(AuditEvent event, HttpHeaders headers) throws Exception {
        return rest.exchange("/internal/v1/events/audit", HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(event), headers), String.class);
    }

    private JsonNode getSummary(String query) throws Exception {
        ResponseEntity<String> response = rest.exchange("/analytics/v1/usage/summary?tenant_id=" + query,
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return readJson(response.getBody());
    }

    private JsonNode getRecentUsage(String query) throws Exception {
        ResponseEntity<String> response = rest.exchange("/analytics/v1/usage/recent" + query,
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return readJson(response.getBody());
    }

    private JsonNode getRecentAudit(String query) throws Exception {
        ResponseEntity<String> response = rest.exchange("/analytics/v1/audit/recent" + query,
                HttpMethod.GET, new HttpEntity<>(adminHeaders()), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return readJson(response.getBody());
    }

    private JsonNode readJson(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (Exception failure) {
            throw new AssertionError("Response is not JSON: " + body, failure);
        }
    }

    private static UsageEvent sampleUsage(String eventId, String tenant, Instant occurredAt, int status,
                                          long inputTokens, long outputTokens, long totalTokens) {
        return new UsageEvent(eventId, occurredAt, tenant, "key-1", "agent-1", "gpt-4o-mini", "/v1/chat", "POST",
                "/v1/chat", status, false, inputTokens, outputTokens, totalTokens, 0, 42L, 500L, "trace",
                status >= 400 ? "ERROR" : null, false, false);
    }

    private static double metricValue(String prometheus, String series) {
        assertThat(prometheus).isNotNull();
        return Arrays.stream(prometheus.split("\n"))
                .filter(line -> line.startsWith(series + " "))
                .map(line -> line.substring(series.length() + 1).trim())
                .mapToDouble(value -> {
                    try {
                        return Double.parseDouble(value);
                    } catch (NumberFormatException failure) {
                        throw new AssertionError("Unexpected Prometheus sample: " + value);
                    }
                })
                .findFirst()
                .orElseThrow(() -> new AssertionError("Prometheus series not found: " + series));
    }
}
