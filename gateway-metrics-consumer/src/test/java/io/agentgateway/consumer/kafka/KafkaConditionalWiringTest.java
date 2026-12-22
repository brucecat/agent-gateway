package io.agentgateway.consumer.kafka;

import io.agentgateway.consumer.config.ConsumerProperties;
import io.agentgateway.consumer.config.KafkaTopicConfiguration;
import io.agentgateway.consumer.ingest.EventIngestionService;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaAdmin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Conditional wiring tests without a broker: listener beans exist only with
 * {@code gateway.kafka.enabled=true}, and the topic/admin beans are the expected
 * shape (usage/audit topics, 1 partition, 1 replica).
 */
class KafkaConditionalWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(EventIngestionService.class, () -> Mockito.mock(EventIngestionService.class))
            .withUserConfiguration(EventKafkaListeners.class);

    @Test
    void listenersAreAbsentWhenKafkaIsDisabledOrUnset() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(EventKafkaListeners.class);
        });
        runner.withPropertyValues("gateway.kafka.enabled=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(EventKafkaListeners.class);
        });
    }

    @Test
    void listenersArePresentOnlyWhenKafkaIsEnabled() {
        runner.withPropertyValues("gateway.kafka.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(EventKafkaListeners.class);
        });
    }

    @Test
    void listenerDelegatesBothMessagesToIngestionService() {
        EventIngestionService ingestion = Mockito.mock(EventIngestionService.class);
        EventKafkaListeners listeners = new EventKafkaListeners(ingestion);

        listeners.onUsageMessage("{\"event_id\":\"e1\"}", "agent-gateway-usage", 0, 11L);
        listeners.onAuditMessage("{\"event_id\":\"e2\"}", "agent-gateway-audit", 0, 12L);

        Mockito.verify(ingestion).ingestUsagePayload("{\"event_id\":\"e1\"}");
        Mockito.verify(ingestion).ingestAuditPayload("{\"event_id\":\"e2\"}");
    }

    @Test
    void listenerRethrowsFailuresSoKafkaCanRetry() {
        EventIngestionService ingestion = Mockito.mock(EventIngestionService.class);
        Mockito.doThrow(new IllegalStateException("store down")).when(ingestion).ingestUsagePayload("bad");
        Mockito.doThrow(new IllegalStateException("store down")).when(ingestion).ingestAuditPayload("bad");
        EventKafkaListeners listeners = new EventKafkaListeners(ingestion);

        assertThatThrownBy(() -> listeners.onUsageMessage("bad", "agent-gateway-usage", 0, 1L))
                .isInstanceOf(IllegalStateException.class).hasMessage("store down");
        assertThatThrownBy(() -> listeners.onAuditMessage("bad", "agent-gateway-audit", 0, 2L))
                .isInstanceOf(IllegalStateException.class).hasMessage("store down");
    }

    @Test
    void topicConfigurationDeclaresOnePartitionOneReplicaTopicsAndKafkaAdmin() {
        ConsumerProperties properties = new ConsumerProperties();
        KafkaTopicConfiguration configuration = new KafkaTopicConfiguration();

        NewTopic usage = configuration.usageEventsTopic(properties);
        NewTopic audit = configuration.auditEventsTopic(properties);

        assertThat(usage.name()).isEqualTo("agent-gateway-usage");
        assertThat(audit.name()).isEqualTo("agent-gateway-audit");
        assertThat(usage.numPartitions()).isEqualTo(1);
        assertThat(audit.numPartitions()).isEqualTo(1);
        assertThat(usage.replicationFactor()).isEqualTo((short) 1);
        assertThat(audit.replicationFactor()).isEqualTo((short) 1);

        KafkaAdmin admin = configuration.metricsKafkaAdmin(properties);
        assertThat(admin).isNotNull();
        assertThat(admin.getConfigurationProperties())
                .containsEntry("bootstrap.servers", "localhost:9092");
    }
}
