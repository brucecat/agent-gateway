package io.agentgateway.consumer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/**
 * Asynchronous usage/audit event consumer: Kafka or HTTP ingest in front of a
 * ClickHouse (or H2 fallback) store, plus tenant-scoped query API and
 * Prometheus counters.
 *
 * <p>{@link DataSourceAutoConfiguration} is excluded on purpose: the H2
 * DataSource is only created when {@code gateway.storage.mode=h2}, so the
 * ClickHouse deployment never opens (or creates) an H2 database file.</p>
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class MetricsConsumerApplication {

    public static void main(String[] args) {
        SpringApplication.run(MetricsConsumerApplication.class, args);
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
