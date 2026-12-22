package io.agentgateway.consumer.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Module configuration bound from the {@code gateway.*} prefix. Defaults mirror
 * the values documented in {@code application.yml}; tokens are read from
 * configuration only and never hard-coded in filters or controllers.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "gateway")
public class ConsumerProperties {

    private String internalToken = "dev-internal-token";
    private String adminToken = "dev-admin-token";
    private Storage storage = new Storage();
    private Kafka kafka = new Kafka();

    @Getter
    @Setter
    public static class Storage {

        /** {@code h2} (default, fallback) or {@code clickhouse}. */
        private String mode = "h2";
        private ClickHouse clickhouse = new ClickHouse();
    }

    @Getter
    @Setter
    public static class ClickHouse {

        private String url = "http://localhost:8123";
        private String database = "agent_gateway";
        private String username = "default";
        private String password = "";
        private Duration connectTimeout = Duration.ofSeconds(3);
        private Duration requestTimeout = Duration.ofSeconds(10);
    }

    @Getter
    @Setter
    public static class Kafka {

        private boolean enabled = false;
        private String bootstrapServers = "localhost:9092";
        private String usageTopic = "agent-gateway-usage";
        private String auditTopic = "agent-gateway-audit";
        private String groupId = "agent-gateway-metrics-consumer";
        private int concurrency = 1;
        private int partitions = 1;
        private int replicas = 1;
    }
}
