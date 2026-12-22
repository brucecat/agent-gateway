package io.agentgateway.consumer.metrics;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Prometheus counters of the consumer. Micrometer renders dots as underscores
 * and appends {@code _total} for counters, so for example
 * {@code agent_gateway.consumer.usage.events} is exposed as
 * {@code agent_gateway_consumer_usage_events_total}.
 *
 * <p>Semantics:</p>
 * <ul>
 *   <li>{@code usage_events_total} / {@code audit_events_total}: events accepted
 *       by the ingestion layer, including idempotent duplicates (202 responses
 *       and successfully consumed Kafka records).</li>
 *   <li>{@code tokens_total{direction}}: token counters for newly stored usage
 *       events only; duplicates are counted in {@code duplicates_total} and do
 *       not inflate token sums. In ClickHouse mode duplicate detection is
 *       eventual (ReplacingMergeTree), so a replayed event can still increment
 *       token counters until it is collapsed.</li>
 *   <li>{@code store_failures_total}: storage read/write failures (H2 or
 *       ClickHouse), including failed query API calls.</li>
 *   <li>{@code ingest_failures_total}: rejected ingest attempts: invalid or
 *       malformed events, 401s on {@code /internal/**}, and malformed HTTP
 *       request bodies.</li>
 * </ul>
 */
@Component
public class ConsumerMetrics {

    private final Counter usageEvents;
    private final Counter auditEvents;
    private final Counter inputTokens;
    private final Counter outputTokens;
    private final Counter totalTokens;
    private final Counter duplicateEvents;
    private final Counter storeFailures;
    private final Counter ingestFailures;

    public ConsumerMetrics(MeterRegistry registry) {
        this.usageEvents = Counter.builder("agent_gateway.consumer.usage.events")
                .description("Usage events accepted by the consumer (HTTP ingest and Kafka)")
                .register(registry);
        this.auditEvents = Counter.builder("agent_gateway.consumer.audit.events")
                .description("Audit events accepted by the consumer (HTTP ingest and Kafka)")
                .register(registry);
        this.inputTokens = tokenCounter(registry, "input");
        this.outputTokens = tokenCounter(registry, "output");
        this.totalTokens = tokenCounter(registry, "total");
        this.duplicateEvents = Counter.builder("agent_gateway.consumer.duplicates")
                .description("Events recognized as idempotent duplicates of an already stored event")
                .register(registry);
        this.storeFailures = Counter.builder("agent_gateway.consumer.store.failures")
                .description("Failed reads or writes against the analytics store")
                .register(registry);
        this.ingestFailures = Counter.builder("agent_gateway.consumer.ingest.failures")
                .description("Ingest attempts rejected due to invalid payloads, malformed JSON or credentials")
                .register(registry);
    }

    private static Counter tokenCounter(MeterRegistry registry, String direction) {
        return Counter.builder("agent_gateway.consumer.tokens")
                .description("Tokens carried by newly stored usage events")
                .tag("direction", direction)
                .register(registry);
    }

    public void recordUsageAccepted(UsageEvent event, boolean newlyStored) {
        usageEvents.increment();
        if (newlyStored) {
            inputTokens.increment(event.inputTokens());
            outputTokens.increment(event.outputTokens());
            totalTokens.increment(event.totalTokens());
        } else {
            duplicateEvents.increment();
        }
    }

    public void recordAuditAccepted(AuditEvent event, boolean newlyStored) {
        auditEvents.increment();
        if (!newlyStored) {
            duplicateEvents.increment();
        }
    }

    public void recordStoreFailure() {
        storeFailures.increment();
    }

    public void recordIngestFailure() {
        ingestFailures.increment();
    }
}
