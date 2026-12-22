package io.agentgateway.consumer.kafka;

import io.agentgateway.consumer.ingest.EventIngestionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/**
 * Kafka consumers for usage and audit topics. Registered only when
 * {@code gateway.kafka.enabled=true}; message values are JSON strings.
 *
 * <p>Processing failures (malformed JSON, invalid event, unavailable store) are
 * logged and rethrown so the listener container's error handler can retry the
 * record; nothing is swallowed and the same counters as HTTP ingest are
 * updated.</p>
 */
@Component
@ConditionalOnProperty(prefix = "gateway.kafka", name = "enabled", havingValue = "true")
public class EventKafkaListeners {

    private static final Logger log = LoggerFactory.getLogger(EventKafkaListeners.class);

    private final EventIngestionService ingestionService;

    public EventKafkaListeners(EventIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @KafkaListener(
            topics = "${gateway.kafka.usage-topic:agent-gateway-usage}",
            groupId = "${gateway.kafka.group-id:agent-gateway-metrics-consumer}",
            concurrency = "${gateway.kafka.concurrency:1}")
    public void onUsageMessage(String payload,
                               @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
                               @Header(KafkaHeaders.RECEIVED_PARTITION) int partition,
                               @Header(KafkaHeaders.OFFSET) long offset) {
        try {
            ingestionService.ingestUsagePayload(payload);
        } catch (RuntimeException failure) {
            log.error("Failed to consume usage event from {}[{}]@{}: {}", topic, partition, offset,
                    failure.getMessage(), failure);
            throw failure;
        }
    }

    @KafkaListener(
            topics = "${gateway.kafka.audit-topic:agent-gateway-audit}",
            groupId = "${gateway.kafka.group-id:agent-gateway-metrics-consumer}",
            concurrency = "${gateway.kafka.concurrency:1}")
    public void onAuditMessage(String payload,
                               @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
                               @Header(KafkaHeaders.RECEIVED_PARTITION) int partition,
                               @Header(KafkaHeaders.OFFSET) long offset) {
        try {
            ingestionService.ingestAuditPayload(payload);
        } catch (RuntimeException failure) {
            log.error("Failed to consume audit event from {}[{}]@{}: {}", topic, partition, offset,
                    failure.getMessage(), failure);
            throw failure;
        }
    }
}
