package io.agentgateway.consumer.storage;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;

import java.time.Instant;
import java.util.List;

/**
 * Persistence contract shared by the H2 and ClickHouse implementations.
 * Implementations must surface storage failures as {@link AnalyticsStoreException}
 * instead of swallowing them.
 */
public interface AnalyticsStore {

    /**
     * Stores a usage event.
     *
     * @return {@code true} when the event was newly stored, {@code false} when an
     *         event with the same {@code event_id} already existed (idempotent duplicate)
     */
    boolean saveUsage(UsageEvent event);

    /**
     * Stores an audit event.
     *
     * @return {@code true} when the event was newly stored, {@code false} when an
     *         event with the same {@code event_id} already existed (idempotent duplicate)
     */
    boolean saveAudit(AuditEvent event);

    /**
     * Aggregates usage events whose {@code occurred_at} is within {@code [from, to)}.
     *
     * @param tenantId optional tenant filter, {@code null} means all tenants
     */
    UsageSummary summarizeUsage(String tenantId, Instant from, Instant to);

    /**
     * Returns at most {@code limit} usage events ordered by {@code occurred_at} descending.
     *
     * @param tenantId optional tenant filter, {@code null} means all tenants
     */
    List<UsageEvent> recentUsage(String tenantId, int limit);

    /**
     * Returns at most {@code limit} audit events ordered by {@code occurred_at} descending.
     *
     * @param tenantId optional tenant filter, {@code null} means all tenants
     */
    List<AuditEvent> recentAudit(String tenantId, int limit);
}
