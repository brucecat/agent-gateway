package io.agentgateway.consumer.service;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.ingest.EventValidationException;
import io.agentgateway.consumer.metrics.ConsumerMetrics;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.AnalyticsStoreException;
import io.agentgateway.consumer.storage.UsageSummary;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Query use cases behind the admin API. Resolves the default time range
 * ({@code to = now}, {@code from = to - 24h}) and clamps the recent-events
 * limit to [1, 200]. Store failures are counted and rethrown.
 */
@Service
public class AnalyticsQueryService {

    public static final Duration DEFAULT_WINDOW = Duration.ofHours(24);
    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

    private final AnalyticsStore store;
    private final ConsumerMetrics metrics;
    private final Clock clock;

    public AnalyticsQueryService(AnalyticsStore store, ConsumerMetrics metrics, Clock clock) {
        this.store = store;
        this.metrics = metrics;
        this.clock = clock;
    }

    public UsageSummary summarizeUsage(String tenantId, Instant from, Instant to) {
        Instant effectiveTo = to != null ? to : clock.instant();
        Instant effectiveFrom = from != null ? from : effectiveTo.minus(DEFAULT_WINDOW);
        if (!effectiveFrom.isBefore(effectiveTo)) {
            throw new EventValidationException("'from' must be before 'to'");
        }
        try {
            return store.summarizeUsage(normalizeTenant(tenantId), effectiveFrom, effectiveTo);
        } catch (AnalyticsStoreException failure) {
            metrics.recordStoreFailure();
            throw failure;
        }
    }

    public List<UsageEvent> recentUsage(String tenantId, int limit) {
        int effectiveLimit = normalizeLimit(limit);
        try {
            return store.recentUsage(normalizeTenant(tenantId), effectiveLimit);
        } catch (AnalyticsStoreException failure) {
            metrics.recordStoreFailure();
            throw failure;
        }
    }

    public List<AuditEvent> recentAudit(String tenantId, int limit) {
        int effectiveLimit = normalizeLimit(limit);
        try {
            return store.recentAudit(normalizeTenant(tenantId), effectiveLimit);
        } catch (AnalyticsStoreException failure) {
            metrics.recordStoreFailure();
            throw failure;
        }
    }

    private static int normalizeLimit(int limit) {
        if (limit < 1) {
            throw new EventValidationException("'limit' must be greater than or equal to 1");
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static String normalizeTenant(String tenantId) {
        return tenantId == null || tenantId.isBlank() ? null : tenantId;
    }
}
