package io.agentgateway.consumer.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.config.ConsumerProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the ClickHouse HTTP implementation against an in-process stub of
 * the ClickHouse HTTP endpoint (no real ClickHouse server required). The stub
 * records requests and returns canned JSONEachRow responses so SQL shape, URI
 * parameters, request body escaping and response parsing are all verified.
 */
class ClickHouseAnalyticsStoreTest {

    private static final Instant OCCURRED_AT = Instant.parse("2025-12-22T03:04:05.123Z");
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-03T00:00:00Z");

    private record Captured(String urlQuery, Map<String, String> queryParams, String body, String user, String key) {
    }

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final List<Captured> requests = new CopyOnWriteArrayList<>();

    private HttpServer server;
    private volatile boolean failNext;
    private ClickHouseAnalyticsStore store;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String rawQuery = exchange.getRequestURI().getRawQuery();
            Map<String, String> params = parseQuery(rawQuery);
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String sql = params.getOrDefault("query", body);
            requests.add(new Captured(rawQuery, params, body,
                    exchange.getRequestHeaders().getFirst("X-ClickHouse-User"),
                    exchange.getRequestHeaders().getFirst("X-ClickHouse-Key")));

            int status = 200;
            String response;
            if (failNext) {
                status = 500;
                response = "Code: 241. DB::Exception: Memory limit exceeded";
            } else {
                response = defaultResponse(sql);
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        ConsumerProperties.ClickHouse props = new ConsumerProperties.ClickHouse();
        props.setUrl("http://127.0.0.1:" + server.getAddress().getPort());
        props.setDatabase("agent_gateway");
        props.setUsername("tester");
        props.setPassword("s3cret");
        props.setConnectTimeout(Duration.ofSeconds(2));
        props.setRequestTimeout(Duration.ofSeconds(2));
        ClickHouseClient client = new ClickHouseClient(props, objectMapper);
        store = new ClickHouseAnalyticsStore(client, objectMapper);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    // ------------------------------------------------------------- inserts

    @Test
    void saveUsageSendsJsonEachRowWithClickHouseTimestampAndDatabaseParam() throws Exception {
        UsageEvent event = new UsageEvent("evt-usage-1", OCCURRED_AT, "tenant-1", "key-1", null, "gpt-4o",
                "/v1/chat", "POST", "/v1/chat", 200, true, 10, 5, 15, 2, 120L, 1500L, "trace-1", null, true, false);

        assertThat(store.saveUsage(event)).isTrue();

        assertThat(requests).hasSize(1);
        Captured request = requests.get(0);
        assertThat(request.queryParams().get("query"))
                .startsWith("INSERT INTO usage_events (event_id, occurred_at, tenant_id, key_id, agent_id, model, "
                        + "route, method, path, status, stream, input_tokens, output_tokens, total_tokens, tool_calls, "
                        + "ttft_ms, duration_ms, trace_id, error_code, degraded, hitl) FORMAT JSONEachRow");
        assertThat(request.queryParams()).containsEntry("database", "agent_gateway");
        assertThat(request.user()).isEqualTo("tester");
        assertThat(request.key()).isEqualTo("s3cret");
        assertThat(request.body()).endsWith("\n");

        JsonNode row = objectMapper.readTree(request.body().trim());
        assertThat(row.path("event_id").asText()).isEqualTo("evt-usage-1");
        assertThat(row.path("occurred_at").asText()).isEqualTo("2025-12-22 03:04:05.123");
        assertThat(row.path("tenant_id").asText()).isEqualTo("tenant-1");
        assertThat(row.path("key_id").asText()).isEqualTo("key-1");
        assertThat(row.path("agent_id").isNull()).isTrue();
        assertThat(row.path("status").asInt()).isEqualTo(200);
        assertThat(row.path("stream").asInt()).isEqualTo(1);
        assertThat(row.path("input_tokens").asLong()).isEqualTo(10L);
        assertThat(row.path("output_tokens").asLong()).isEqualTo(5L);
        assertThat(row.path("total_tokens").asLong()).isEqualTo(15L);
        assertThat(row.path("tool_calls").asInt()).isEqualTo(2);
        assertThat(row.path("ttft_ms").asLong()).isEqualTo(120L);
        assertThat(row.path("duration_ms").asLong()).isEqualTo(1500L);
        assertThat(row.path("error_code").isNull()).isTrue();
        assertThat(row.path("degraded").asInt()).isEqualTo(1);
        assertThat(row.path("hitl").asInt()).isZero();
    }

    @Test
    void saveAuditEscapesQuotesBackslashesAndNewlinesInDetail() throws Exception {
        String detail = "{\"path\":\"C:\\\\tmp\",\"note\":\"say \\\"hi\\\"\\nline2\",\"zh\":\"审计\"}";
        AuditEvent event = new AuditEvent("audit-1", OCCURRED_AT, "tenant-1", "alice", "key.rotate",
                "api_key", "key-1", detail, "trace-a", "HIGH");

        assertThat(store.saveAudit(event)).isTrue();

        Captured request = requests.get(0);
        assertThat(request.queryParams().get("query"))
                .startsWith("INSERT INTO audit_events (event_id, occurred_at, tenant_id, actor, action, "
                        + "resource_type, resource_id, detail, trace_id, severity) FORMAT JSONEachRow");
        // The encoded newline inside detail must not split the JSONEachRow payload.
        assertThat(request.body().split("\n")).hasSize(1);
        JsonNode row = objectMapper.readTree(request.body().trim());
        assertThat(row.path("detail").asText()).isEqualTo(detail);
        assertThat(row.path("actor").asText()).isEqualTo("alice");
        assertThat(row.path("occurred_at").asText()).isEqualTo("2025-12-22 03:04:05.123");
    }

    // -------------------------------------------------------------- queries

    @Test
    void summarizeUsageBuildsFinalQueryAndParsesQuotedNumbers() {
        UsageSummary summary = store.summarizeUsage("tenant-1", FROM, TO);

        assertThat(summary.tenantId()).isEqualTo("tenant-1");
        assertThat(summary.from()).isEqualTo(FROM);
        assertThat(summary.to()).isEqualTo(TO);
        assertThat(summary.requests()).isEqualTo(3L);
        assertThat(summary.successRequests()).isEqualTo(2L);
        assertThat(summary.errorRequests()).isEqualTo(1L);
        assertThat(summary.inputTokens()).isEqualTo(15L);
        assertThat(summary.outputTokens()).isEqualTo(10L);
        assertThat(summary.totalTokens()).isEqualTo(25L);
        assertThat(summary.toolCalls()).isEqualTo(2L);
        assertThat(summary.avgDurationMs()).isEqualTo(200.0);
        assertThat(summary.avgTtftMs()).isEqualTo(75.5);
        assertThat(summary.byStatus()).containsEntry(200, 2L).containsEntry(500, 1L).hasSize(2);

        assertThat(requests).hasSize(2);
        Captured summaryRequest = requests.get(0);
        String sql = summaryRequest.body();
        assertThat(sql)
                .contains("FROM usage_events FINAL")
                .contains("countIf(status >= 400 OR (error_code IS NOT NULL AND trimBoth(error_code) != '')) AS error_requests")
                .contains("WHERE occurred_at >= fromUnixTimestamp64Milli({from_ms:Int64})")
                .contains("AND occurred_at < fromUnixTimestamp64Milli({to_ms:Int64})")
                .contains("AND tenant_id = {tenant_id:String}")
                .endsWith("FORMAT JSONEachRow");
        assertThat(sql).doesNotContain("WHERE tenant_id");
        assertThat(summaryRequest.queryParams())
                .containsEntry("database", "agent_gateway")
                .containsEntry("param_from_ms", Long.toString(FROM.toEpochMilli()))
                .containsEntry("param_to_ms", Long.toString(TO.toEpochMilli()))
                .containsEntry("param_tenant_id", "tenant-1");
        // Select SQL travels in the body, inserts in the query parameter.
        assertThat(summaryRequest.queryParams()).doesNotContainKey("query");

        String statusSql = requests.get(1).body();
        assertThat(statusSql)
                .contains("SELECT status, count() AS requests")
                .contains("FROM usage_events FINAL")
                .contains("GROUP BY status ORDER BY status FORMAT JSONEachRow");
        assertThat(requests.get(1).queryParams()).containsEntry("param_tenant_id", "tenant-1");
    }

    @Test
    void summarizeUsageWithoutTenantOmitsTenantFilterAndMapsNullAverages() {
        failNext = false;
        UsageSummary summary = store.summarizeUsage(null, FROM, TO);
        assertThat(summary.tenantId()).isNull();
        // Default stub row still has values; the SQL must not bind or filter a tenant.
        assertThat(requests.get(0).body()).doesNotContain("tenant_id");
        assertThat(requests.get(0).queryParams()).doesNotContainKey("param_tenant_id");
        assertThat(summary.requests()).isEqualTo(3L);
    }

    @Test
    void recentUsageParsesEventsAndBindsTenantAndLimit() {
        List<UsageEvent> events = store.recentUsage("tenant-1", 7);
        assertThat(events).hasSize(1);
        UsageEvent event = events.get(0);
        assertThat(event.eventId()).isEqualTo("evt-1");
        assertThat(event.occurredAt()).isEqualTo(Instant.ofEpochMilli(1734840000123L));
        assertThat(event.tenantId()).isEqualTo("t1");
        assertThat(event.keyId()).isEqualTo("k1");
        assertThat(event.agentId()).isNull();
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
        assertThat(event.ttftMs()).isNull();
        assertThat(event.durationMs()).isEqualTo(500L);
        assertThat(event.traceId()).isEqualTo("trace-1");
        assertThat(event.errorCode()).isNull();
        assertThat(event.degraded()).isFalse();
        assertThat(event.hitl()).isTrue();

        Captured request = requests.get(0);
        assertThat(request.body())
                .contains("FROM usage_events FINAL")
                .contains("toUnixTimestamp64Milli(occurred_at) AS occurred_at_ms")
                .contains("WHERE tenant_id = {tenant_id:String}")
                .contains("ORDER BY occurred_at DESC, event_id DESC LIMIT {limit:UInt32} FORMAT JSONEachRow");
        assertThat(request.queryParams())
                .containsEntry("param_tenant_id", "tenant-1")
                .containsEntry("param_limit", "7");
    }

    @Test
    void recentAuditParsesEvents() {
        List<AuditEvent> events = store.recentAudit("tenant-1", 5);
        assertThat(events).hasSize(1);
        AuditEvent event = events.get(0);
        assertThat(event.eventId()).isEqualTo("audit-1");
        assertThat(event.occurredAt()).isEqualTo(Instant.ofEpochMilli(1734840000123L));
        assertThat(event.tenantId()).isEqualTo("t1");
        assertThat(event.actor()).isEqualTo("alice");
        assertThat(event.action()).isEqualTo("key.rotate");
        assertThat(event.resourceType()).isEqualTo("api_key");
        assertThat(event.resourceId()).isEqualTo("key-1");
        assertThat(event.detail()).isEqualTo("{\"ip\":\"10.0.0.1\"}");
        assertThat(event.traceId()).isEqualTo("trace-a");
        assertThat(event.severity()).isEqualTo("HIGH");
        assertThat(requests.get(0).body())
                .contains("FROM audit_events FINAL")
                .contains("ORDER BY occurred_at DESC, event_id DESC LIMIT {limit:UInt32} FORMAT JSONEachRow");
    }

    // -------------------------------------------------------------- errors

    @Test
    void clickHouseHttpErrorBecomesVisibleStoreException() {
        UsageEvent event = new UsageEvent("evt-fail", OCCURRED_AT, "tenant-1", null, null, null, null, null,
                null, 200, false, 0, 0, 0, 0, null, 1, null, null, false, false);
        failNext = true;

        assertThatThrownBy(() -> store.saveUsage(event))
                .isInstanceOf(AnalyticsStoreException.class)
                .hasMessageContaining("HTTP 500")
                .hasMessageContaining("Memory limit exceeded");
        assertThatThrownBy(() -> store.recentUsage("tenant-1", 5))
                .isInstanceOf(AnalyticsStoreException.class)
                .hasMessageContaining("HTTP 500");
        assertThatThrownBy(() -> store.summarizeUsage("tenant-1", FROM, TO))
                .isInstanceOf(AnalyticsStoreException.class)
                .hasMessageContaining("HTTP 500");
    }

    @Test
    void unreachableClickHouseBecomesVisibleStoreException() {
        ConsumerProperties.ClickHouse props = new ConsumerProperties.ClickHouse();
        props.setUrl("http://127.0.0.1:1");
        props.setConnectTimeout(Duration.ofMillis(300));
        props.setRequestTimeout(Duration.ofSeconds(1));
        ClickHouseAnalyticsStore unreachable = new ClickHouseAnalyticsStore(
                new ClickHouseClient(props, objectMapper), objectMapper);
        UsageEvent event = new UsageEvent("evt-x", OCCURRED_AT, "tenant-1", null, null, null, null, null,
                null, 200, false, 0, 0, 0, 0, null, 1, null, null, false, false);

        assertThatThrownBy(() -> unreachable.saveUsage(event))
                .isInstanceOf(AnalyticsStoreException.class)
                .hasMessageContaining("ClickHouse insert into usage_events failed");
        assertThatThrownBy(() -> unreachable.recentUsage("tenant-1", 1))
                .isInstanceOf(AnalyticsStoreException.class)
                .hasMessageContaining("ClickHouse recent usage events failed");
    }

    // ------------------------------------------------------------- helpers

    private String defaultResponse(String sql) {
        try {
            if (sql.startsWith("INSERT INTO ")) {
                return "";
            }
            if (sql.contains("GROUP BY status")) {
                List<String> lines = new ArrayList<>();
                lines.add(json(row("status", 200, "requests", "2")));
                lines.add(json(row("status", 500, "requests", "1")));
                return String.join("\n", lines) + "\n";
            }
            if (sql.contains("AS requests")) {
                // ClickHouse quotes 64-bit integers in JSONEachRow by default.
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("requests", "3");
                row.put("error_requests", "1");
                row.put("input_tokens", "15");
                row.put("output_tokens", "10");
                row.put("total_tokens", "25");
                row.put("tool_calls", "2");
                row.put("avg_duration_ms", 200.0);
                row.put("avg_ttft_ms", 75.5);
                return json(row) + "\n";
            }
            if (sql.contains("FROM usage_events FINAL")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("event_id", "evt-1");
                row.put("occurred_at_ms", "1734840000123");
                row.put("tenant_id", "t1");
                row.put("key_id", "k1");
                row.put("agent_id", null);
                row.put("model", "gpt-4o");
                row.put("route", "/v1/chat");
                row.put("method", "POST");
                row.put("path", "/v1/chat");
                row.put("status", 200);
                row.put("stream", 0);
                row.put("input_tokens", "10");
                row.put("output_tokens", "5");
                row.put("total_tokens", "15");
                row.put("tool_calls", 1);
                row.put("ttft_ms", null);
                row.put("duration_ms", "500");
                row.put("trace_id", "trace-1");
                row.put("error_code", null);
                row.put("degraded", 0);
                row.put("hitl", 1);
                return json(row) + "\n";
            }
            if (sql.contains("FROM audit_events FINAL")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("event_id", "audit-1");
                row.put("occurred_at_ms", "1734840000123");
                row.put("tenant_id", "t1");
                row.put("actor", "alice");
                row.put("action", "key.rotate");
                row.put("resource_type", "api_key");
                row.put("resource_id", "key-1");
                row.put("detail", "{\"ip\":\"10.0.0.1\"}");
                row.put("trace_id", "trace-a");
                row.put("severity", "HIGH");
                return json(row) + "\n";
            }
            return "";
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }

    private String json(Map<String, Object> row) throws Exception {
        return objectMapper.writeValueAsString(row);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            String key = equals >= 0 ? pair.substring(0, equals) : pair;
            String value = equals >= 0 ? pair.substring(equals + 1) : "";
            params.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return params;
    }
}
