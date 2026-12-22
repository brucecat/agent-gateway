package io.agentgateway.consumer.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ClickHouse store using the HTTP interface.
 *
 * <p><b>Idempotency:</b> the DDL in {@code clickhouse/init.sql} defines
 * {@code ReplacingMergeTree(occurred_at)} with {@code ORDER BY (event_id)}.
 * Re-delivering the same {@code event_id} writes another physical row which a
 * background merge collapses to the newest version. All read queries use
 * {@code FINAL}, so duplicates are collapsed at query time as well and summary
 * counts stay correct before the merge happens. Because ClickHouse cannot
 * synchronously reject a duplicate over HTTP, {@link #saveUsage} and
 * {@link #saveAudit} always report the event as newly stored; the H2 mode gives
 * exact duplicate detection through its primary key.</p>
 */
public class ClickHouseAnalyticsStore implements AnalyticsStore {

    static final String USAGE_TABLE = "usage_events";
    static final String AUDIT_TABLE = "audit_events";
    private static final DateTimeFormatter CLICKHOUSE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final ClickHouseClient client;
    private final ObjectMapper objectMapper;

    public ClickHouseAnalyticsStore(ClickHouseClient client, ObjectMapper objectMapper) {
        this.client = client;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean saveUsage(UsageEvent event) {
        client.insertRows(USAGE_TABLE, List.of(usageRow(event)));
        return true;
    }

    @Override
    public boolean saveAudit(AuditEvent event) {
        client.insertRows(AUDIT_TABLE, List.of(auditRow(event)));
        return true;
    }

    @Override
    public UsageSummary summarizeUsage(String tenantId, Instant from, Instant to) {
        Map<String, String> parameters = timeParameters(from, to);
        StringBuilder sql = new StringBuilder("""
                SELECT count() AS requests,
                       countIf(status >= 400 OR (error_code IS NOT NULL AND trimBoth(error_code) != '')) AS error_requests,
                       sum(input_tokens) AS input_tokens,
                       sum(output_tokens) AS output_tokens,
                       sum(total_tokens) AS total_tokens,
                       sum(tool_calls) AS tool_calls,
                       avg(duration_ms) AS avg_duration_ms,
                       avg(ttft_ms) AS avg_ttft_ms
                FROM usage_events FINAL
                WHERE occurred_at >= fromUnixTimestamp64Milli({from_ms:Int64})
                  AND occurred_at < fromUnixTimestamp64Milli({to_ms:Int64})""");
        appendTenantFilter(sql, parameters, tenantId, " AND ");
        sql.append(" FORMAT JSONEachRow");

        List<JsonNode> rows = parseRows(client.select(sql.toString(), parameters, "usage summary"));
        JsonNode row = rows.isEmpty() ? null : rows.get(0);
        long requests = longValue(row, "requests");
        long errorRequests = longValue(row, "error_requests");
        return new UsageSummary(tenantId, from, to, requests, requests - errorRequests, errorRequests,
                longValue(row, "input_tokens"), longValue(row, "output_tokens"), longValue(row, "total_tokens"),
                longValue(row, "tool_calls"), nullableDouble(row, "avg_duration_ms"),
                nullableDouble(row, "avg_ttft_ms"), statusBreakdown(tenantId, from, to));
    }

    private Map<Integer, Long> statusBreakdown(String tenantId, Instant from, Instant to) {
        Map<String, String> parameters = timeParameters(from, to);
        StringBuilder sql = new StringBuilder("""
                SELECT status, count() AS requests
                FROM usage_events FINAL
                WHERE occurred_at >= fromUnixTimestamp64Milli({from_ms:Int64})
                  AND occurred_at < fromUnixTimestamp64Milli({to_ms:Int64})""");
        appendTenantFilter(sql, parameters, tenantId, " AND ");
        sql.append(" GROUP BY status ORDER BY status FORMAT JSONEachRow");

        Map<Integer, Long> byStatus = new LinkedHashMap<>();
        for (JsonNode row : parseRows(client.select(sql.toString(), parameters, "usage status breakdown"))) {
            byStatus.put(row.path("status").asInt(), longValue(row, "requests"));
        }
        return byStatus;
    }

    @Override
    public List<UsageEvent> recentUsage(String tenantId, int limit) {
        Map<String, String> parameters = new LinkedHashMap<>();
        StringBuilder sql = new StringBuilder("""
                SELECT event_id,
                       toUnixTimestamp64Milli(occurred_at) AS occurred_at_ms,
                       tenant_id, key_id, agent_id, model, route, method, path, status, stream,
                       input_tokens, output_tokens, total_tokens, tool_calls, ttft_ms, duration_ms,
                       trace_id, error_code, degraded, hitl
                FROM usage_events FINAL""");
        appendTenantFilter(sql, parameters, tenantId, " WHERE ");
        sql.append(" ORDER BY occurred_at DESC, event_id DESC LIMIT {limit:UInt32} FORMAT JSONEachRow");
        parameters.put("limit", Integer.toString(limit));

        List<UsageEvent> events = new ArrayList<>();
        for (JsonNode row : parseRows(client.select(sql.toString(), parameters, "recent usage events"))) {
            events.add(toUsageEvent(row));
        }
        return events;
    }

    @Override
    public List<AuditEvent> recentAudit(String tenantId, int limit) {
        Map<String, String> parameters = new LinkedHashMap<>();
        StringBuilder sql = new StringBuilder("""
                SELECT event_id,
                       toUnixTimestamp64Milli(occurred_at) AS occurred_at_ms,
                       tenant_id, actor, action, resource_type, resource_id, detail, trace_id, severity
                FROM audit_events FINAL""");
        appendTenantFilter(sql, parameters, tenantId, " WHERE ");
        sql.append(" ORDER BY occurred_at DESC, event_id DESC LIMIT {limit:UInt32} FORMAT JSONEachRow");
        parameters.put("limit", Integer.toString(limit));

        List<AuditEvent> events = new ArrayList<>();
        for (JsonNode row : parseRows(client.select(sql.toString(), parameters, "recent audit events"))) {
            events.add(toAuditEvent(row));
        }
        return events;
    }

    private static void appendTenantFilter(StringBuilder sql, Map<String, String> parameters, String tenantId,
                                           String prefix) {
        if (tenantId != null && !tenantId.isBlank()) {
            sql.append(prefix).append("tenant_id = {tenant_id:String}");
            parameters.put("tenant_id", tenantId);
        }
    }

    private static Map<String, String> timeParameters(Instant from, Instant to) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("from_ms", Long.toString(from.toEpochMilli()));
        parameters.put("to_ms", Long.toString(to.toEpochMilli()));
        return parameters;
    }

    private static Map<String, Object> usageRow(UsageEvent event) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("event_id", event.eventId());
        row.put("occurred_at", clickHouseTimestamp(event.occurredAt()));
        row.put("tenant_id", event.tenantId());
        row.put("key_id", event.keyId());
        row.put("agent_id", event.agentId());
        row.put("model", event.model());
        row.put("route", event.route());
        row.put("method", event.method());
        row.put("path", event.path());
        row.put("status", event.status());
        row.put("stream", event.stream() ? 1 : 0);
        row.put("input_tokens", event.inputTokens());
        row.put("output_tokens", event.outputTokens());
        row.put("total_tokens", event.totalTokens());
        row.put("tool_calls", event.toolCalls());
        row.put("ttft_ms", event.ttftMs());
        row.put("duration_ms", event.durationMs());
        row.put("trace_id", event.traceId());
        row.put("error_code", event.errorCode());
        row.put("degraded", event.degraded() ? 1 : 0);
        row.put("hitl", event.hitl() ? 1 : 0);
        return row;
    }

    private static Map<String, Object> auditRow(AuditEvent event) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("event_id", event.eventId());
        row.put("occurred_at", clickHouseTimestamp(event.occurredAt()));
        row.put("tenant_id", event.tenantId());
        row.put("actor", event.actor());
        row.put("action", event.action());
        row.put("resource_type", event.resourceType());
        row.put("resource_id", event.resourceId());
        row.put("detail", event.detail());
        row.put("trace_id", event.traceId());
        row.put("severity", event.severity());
        return row;
    }

    /**
     * ClickHouse's JSONEachRow parser accepts DateTime64(3) as
     * "yyyy-MM-dd HH:mm:ss.SSS" but not as a JSON number with a fractional part.
     * The client pins session_timezone=UTC, so this textual UTC value round-trips
     * the original Instant exactly.
     */
    private static String clickHouseTimestamp(Instant instant) {
        return CLICKHOUSE_TIMESTAMP.format(instant);
    }

    private UsageEvent toUsageEvent(JsonNode row) {
        return new UsageEvent(
                text(row, "event_id"),
                Instant.ofEpochMilli(requiredLong(row, "occurred_at_ms")),
                text(row, "tenant_id"),
                text(row, "key_id"),
                text(row, "agent_id"),
                text(row, "model"),
                text(row, "route"),
                text(row, "method"),
                text(row, "path"),
                row.path("status").asInt(),
                flag(row, "stream"),
                row.path("input_tokens").asLong(),
                row.path("output_tokens").asLong(),
                row.path("total_tokens").asLong(),
                row.path("tool_calls").asInt(),
                nullableLong(row, "ttft_ms"),
                row.path("duration_ms").asLong(),
                text(row, "trace_id"),
                text(row, "error_code"),
                flag(row, "degraded"),
                flag(row, "hitl"));
    }

    private AuditEvent toAuditEvent(JsonNode row) {
        return new AuditEvent(
                text(row, "event_id"),
                Instant.ofEpochMilli(requiredLong(row, "occurred_at_ms")),
                text(row, "tenant_id"),
                text(row, "actor"),
                text(row, "action"),
                text(row, "resource_type"),
                text(row, "resource_id"),
                text(row, "detail"),
                text(row, "trace_id"),
                text(row, "severity"));
    }

    private List<JsonNode> parseRows(String body) {
        List<JsonNode> rows = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return rows;
        }
        for (String line : body.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                rows.add(objectMapper.readTree(line));
            } catch (JsonProcessingException failure) {
                throw new AnalyticsStoreException("Failed to parse ClickHouse response row", failure);
            }
        }
        return rows;
    }

    private static String text(JsonNode row, String field) {
        JsonNode value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static long requiredLong(JsonNode row, String field) {
        JsonNode value = row == null ? null : row.get(field);
        if (value == null || value.isNull()) {
            throw new AnalyticsStoreException("ClickHouse response is missing field '" + field + "'");
        }
        return value.asLong();
    }

    private static long longValue(JsonNode row, String field) {
        if (row == null) {
            return 0L;
        }
        JsonNode value = row.get(field);
        return value == null || value.isNull() ? 0L : value.asLong();
    }

    private static Long nullableLong(JsonNode row, String field) {
        JsonNode value = row.get(field);
        return value == null || value.isNull() ? null : value.asLong();
    }

    private static Double nullableDouble(JsonNode row, String field) {
        if (row == null) {
            return null;
        }
        JsonNode value = row.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        double parsed = value.asDouble(Double.NaN);
        return Double.isNaN(parsed) || Double.isInfinite(parsed) ? null : parsed;
    }

    private static boolean flag(JsonNode row, String field) {
        JsonNode value = row.get(field);
        return value != null && !value.isNull() && value.asInt() != 0;
    }
}
