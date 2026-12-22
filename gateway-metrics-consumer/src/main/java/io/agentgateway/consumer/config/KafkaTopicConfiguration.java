package io.agentgateway.consumer.config;

import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

import java.util.HashMap;
import java.util.Map;

/**
 * Kafka admin wiring, created only when {@code gateway.kafka.enabled=true}.
 * Declares the usage/audit topics (1 partition, 1 replica by default) through
 * NewTopic beans. While Kafka is disabled none of these beans exist, so no
 * broker connection is attempted.
 */
@Configuration
@ConditionalOnProperty(prefix = "gateway.kafka", name = "enabled", havingValue = "true")
public class KafkaTopicConfiguration {

    @Bean
    public KafkaAdmin metricsKafkaAdmin(ConsumerProperties properties) {
        Map<String, Object> configs = new HashMap<>();
        configs.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getKafka().getBootstrapServers());
        KafkaAdmin admin = new KafkaAdmin(configs);
        admin.setAutoCreate(true);
        admin.setFatalIfBrokerNotAvailable(false);
        return admin;
    }

    @Bean
    public NewTopic usageEventsTopic(ConsumerProperties properties) {
        return topic(properties.getKafka().getUsageTopic(), properties);
    }

    @Bean
    public NewTopic auditEventsTopic(ConsumerProperties properties) {
        return topic(properties.getKafka().getAuditTopic(), properties);
    }

    private static NewTopic topic(String name, ConsumerProperties properties) {
        ConsumerProperties.Kafka kafka = properties.getKafka();
        return TopicBuilder.name(name).partitions(kafka.getPartitions()).replicas(kafka.getReplicas()).build();
    }
}
