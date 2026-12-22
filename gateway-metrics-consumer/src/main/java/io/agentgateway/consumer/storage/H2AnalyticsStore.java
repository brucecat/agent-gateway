package io.agentgateway.consumer.storage;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JdbcTemplate based store for H2 (default/fallback mode). The primary key on
 * {@code event_id} provides idempotency: a duplicate insert is reported as
 * "not newly stored" instead of failing the request.
 */
public class H2AnalyticsStore implements AnalyticsStore {

    private static final String USAGE_COLUMNS = "event_id, occurred_at, tenant_id, key_id, agent_id, model, route, "
            + "method, path, status, stream, input_tokens, output_tokens, total_tokens, tool_calls, ttft_ms, "
            + "duration_ms, trace_id, error_code, degraded, hitl";

    private static final String AUDIT_COLUMNS = "event_id, occurred_at, tenant_id, actor, action, resource_type, "
            + "resource_id, detail, trace_id, severity";

    private final JdbcTemplate jdbc;

    public H2AnalyticsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean saveUsage(UsageEvent event) {
        String sql = "INSERT INTO usage_event (" + USAGE_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try {
            jdbc.update(sql,
                    event.eventId(), toDbTime(event.occurredAt()), event.tenantId(), event.keyId(), event.agentId(),
                    event.model(), event.route(), event.method(), event.path(), event.status(), event.stream(),
                    event.inputTokens(), event.outputTokens(), event.totalTokens(), event.toolCalls(), event.ttftMs(),
                    event.durationMs(), event.traceId(), event.errorCode(), event.degraded(), event.hitl());
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        } catch (DataAccessException failure) {
            throw new AnalyticsStoreException("Failed to store usage event " + event.eventId() + " in H2", failure);
        }
    }

    @Override
    public boolean saveAudit(AuditEvent event) {
        String sql = "INSERT INTO audit_event (" + AUDIT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try {
            jdbc.update(sql,
                    event.eventId(), toDbTime(event.occurredAt()), event.tenantId(), event.actor(), event.action(),
                    event.resourceType(), event.resourceId(), event.detail(), event.traceId(), event.severity());
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        } catch (DataAccessException failure) {
            throw new AnalyticsStoreException("Failed to store audit event " + event.eventId() + " in H2", failure);
        }
    }

    @Override
    public UsageSummary summarizeUsage(String tenantId, Instant from, Instant to) {
        StringBuilder sql = new StringBuilder("""
                SELECT COUNT(*) AS requests,
                       COALESCE(SUM(CASE WHEN status >= 400 OR (error_code IS NOT NULL AND TRIM(error_code) <> '')
                                         THEN 1 ELSE 0 END), 0) AS error_requests,
                       COALESCE(SUM(input_tokens), 0) AS input_tokens,
                       COALESCE(SUM(output_tokens), 0) AS output_tokens,
                       COALESCE(SUM(total_tokens), 0) AS total_tokens,
                       COALESCE(SUM(tool_calls), 0) AS tool_calls,
                       AVG(duration_ms) AS avg_duration_ms,
                       AVG(ttft_ms) AS avg_ttft_ms
                FROM usage_event
                WHERE occurred_at >= ? AND occurred_at < ?""");
        List<Object> args = new ArrayList<>();
        args.add(toDbTime(from));
        args.add(toDbTime(to));
        if (hasText(tenantId)) {
            sql.append(" AND tenant_id = ?");
            args.add(tenantId);
        }
        try {
            UsageSummary aggregate = jdbc.queryForObject(sql.toString(), (rs, rowNum) -> {
                long requests = rs.getLong("requests");
                long errorRequests = rs.getLong("error_requests");
                double avgDuration = rs.getDouble("avg_duration_ms");
                Double avgDurationMs = rs.wasNull() ? null : avgDuration;
                double avgTtft = rs.getDouble("avg_ttft_ms");
                Double avgTtftMs = rs.wasNull() ? null : avgTtft;
                return new UsageSummary(tenantId, from, to, requests, requests - errorRequests, errorRequests,
                        rs.getLong("input_tokens"), rs.getLong("output_tokens"), rs.getLong("total_tokens"),
                        rs.getLong("tool_calls"), avgDurationMs, avgTtftMs, Map.of());
            }, args.toArray());
            if (aggregate == null) {
                return new UsageSummary(tenantId, from, to, 0, 0, 0, 0, 0, 0, 0, null, null, Map.of());
            }
            return new UsageSummary(tenantId, from, to, aggregate.requests(), aggregate.successRequests(),
                    aggregate.errorRequests(), aggregate.inputTokens(), aggregate.outputTokens(),
                    aggregate.totalTokens(), aggregate.toolCalls(), aggregate.avgDurationMs(),
                    aggregate.avgTtftMs(), statusBreakdown(tenantId, from, to));
        } catch (DataAccessException failure) {
            throw new AnalyticsStoreException("Failed to summarize usage events in H2", failure);
        }
    }

    private Map<Integer, Long> statusBreakdown(String tenantId, Instant from, Instant to) {
        StringBuilder sql = new StringBuilder(
                "SELECT status, COUNT(*) AS requests FROM usage_event WHERE occurred_at >= ? AND occurred_at < ?");
        List<Object> args = new ArrayList<>();
        args.add(toDbTime(from));
        args.add(toDbTime(to));
        if (hasText(tenantId)) {
            sql.append(" AND tenant_id = ?");
            args.add(tenantId);
        }
        sql.append(" GROUP BY status ORDER BY status");
        Map<Integer, Long> byStatus = new LinkedHashMap<>();
        jdbc.query(sql.toString(),
                (RowCallbackHandler) rs -> byStatus.put(rs.getInt("status"), rs.getLong("requests")),
                args.toArray());
        return byStatus;
    }

    @Override
    public List<UsageEvent> recentUsage(String tenantId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + USAGE_COLUMNS + " FROM usage_event");
        List<Object> args = new ArrayList<>();
        if (hasText(tenantId)) {
            sql.append(" WHERE tenant_id = ?");
            args.add(tenantId);
        }
        sql.append(" ORDER BY occurred_at DESC, event_id DESC LIMIT ?");
        args.add(limit);
        try {
            return jdbc.query(sql.toString(), this::mapUsage, args.toArray());
        } catch (DataAccessException failure) {
            throw new AnalyticsStoreException("Failed to load recent usage events from H2", failure);
        }
    }

    @Override
    public List<AuditEvent> recentAudit(String tenantId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + AUDIT_COLUMNS + " FROM audit_event");
        List<Object> args = new ArrayList<>();
        if (hasText(tenantId)) {
            sql.append(" WHERE tenant_id = ?");
            args.add(tenantId);
        }
        sql.append(" ORDER BY occurred_at DESC, event_id DESC LIMIT ?");
        args.add(limit);
        try {
            return jdbc.query(sql.toString(), this::mapAudit, args.toArray());
        } catch (DataAccessException failure) {
            throw new AnalyticsStoreException("Failed to load recent audit events from H2", failure);
        }
    }

    private UsageEvent mapUsage(ResultSet rs, int rowNum) throws SQLException {
        long ttft = rs.getLong("ttft_ms");
        Long ttftMs = rs.wasNull() ? null : ttft;
        return new UsageEvent(
                rs.getString("event_id"),
                fromDbTime(rs.getObject("occurred_at", OffsetDateTime.class)),
                rs.getString("tenant_id"),
                rs.getString("key_id"),
                rs.getString("agent_id"),
                rs.getString("model"),
                rs.getString("route"),
                rs.getString("method"),
                rs.getString("path"),
                rs.getInt("status"),
                rs.getBoolean("stream"),
                rs.getLong("input_tokens"),
                rs.getLong("output_tokens"),
                rs.getLong("total_tokens"),
                rs.getInt("tool_calls"),
                ttftMs,
                rs.getLong("duration_ms"),
                rs.getString("trace_id"),
                rs.getString("error_code"),
                rs.getBoolean("degraded"),
                rs.getBoolean("hitl"));
    }

    private AuditEvent mapAudit(ResultSet rs, int rowNum) throws SQLException {
        return new AuditEvent(
                rs.getString("event_id"),
                fromDbTime(rs.getObject("occurred_at", OffsetDateTime.class)),
                rs.getString("tenant_id"),
                rs.getString("actor"),
                rs.getString("action"),
                rs.getString("resource_type"),
                rs.getString("resource_id"),
                rs.getString("detail"),
                rs.getString("trace_id"),
                rs.getString("severity"));
    }

    private static OffsetDateTime toDbTime(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant fromDbTime(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
