package io.agentgateway.consumer.api;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.ingest.EventValidationException;
import io.agentgateway.consumer.service.AnalyticsQueryService;
import io.agentgateway.consumer.storage.UsageSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * Admin query API. {@code X-Admin-Token} is enforced for {@code /analytics/**}
 * by {@code TokenAuthFilter}.
 */
@RestController
@RequestMapping("/analytics/v1")
public class AnalyticsQueryController {

    private final AnalyticsQueryService queryService;

    public AnalyticsQueryController(AnalyticsQueryService queryService) {
        this.queryService = queryService;
    }

    /**
     * {@code from}/{@code to} are optional ISO-8601 instants. Defaults:
     * {@code to = now}, {@code from = to - 24h}; the effective range is echoed
     * in the response.
     */
    @GetMapping("/usage/summary")
    public UsageSummary usageSummary(
            @RequestParam(name = "tenant_id", required = false) String tenantId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return queryService.summarizeUsage(tenantId, parseInstant(from, "from"), parseInstant(to, "to"));
    }

    @GetMapping("/usage/recent")
    public List<UsageEvent> recentUsage(
            @RequestParam(name = "tenant_id", required = false) String tenantId,
            @RequestParam(defaultValue = "50") int limit) {
        return queryService.recentUsage(tenantId, limit);
    }

    @GetMapping("/audit/recent")
    public List<AuditEvent> recentAudit(
            @RequestParam(name = "tenant_id", required = false) String tenantId,
            @RequestParam(defaultValue = "50") int limit) {
        return queryService.recentAudit(tenantId, limit);
    }

    private static Instant parseInstant(String raw, String parameter) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException notUtc) {
            try {
                // A literal '+' in an unencoded query string arrives as a space.
                return OffsetDateTime.parse(value.replace(' ', '+')).toInstant();
            } catch (DateTimeParseException invalid) {
                throw new EventValidationException("'" + parameter
                        + "' must be an ISO-8601 instant, e.g. 2026-01-01T00:00:00Z");
            }
        }
    }
}
