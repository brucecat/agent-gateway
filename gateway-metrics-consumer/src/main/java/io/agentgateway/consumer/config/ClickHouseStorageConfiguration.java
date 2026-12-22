package io.agentgateway.consumer.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.ClickHouseAnalyticsStore;
import io.agentgateway.consumer.storage.ClickHouseClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ClickHouse mode: all details are written and queried over the HTTP interface.
 * No connection is opened at startup; connection errors surface on the first
 * ingest/query as {@code AnalyticsStoreException}.
 */
@Configuration
@ConditionalOnProperty(prefix = "gateway.storage", name = "mode", havingValue = "clickhouse")
public class ClickHouseStorageConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ClickHouseStorageConfiguration.class);

    @Bean
    public AnalyticsStore analyticsStore(ConsumerProperties properties, ObjectMapper objectMapper) {
        ConsumerProperties.ClickHouse clickHouse = properties.getStorage().getClickhouse();
        log.info("Using ClickHouse analytics store at {} (database={})", clickHouse.getUrl(), clickHouse.getDatabase());
        ClickHouseClient client = new ClickHouseClient(clickHouse, objectMapper);
        return new ClickHouseAnalyticsStore(client, objectMapper);
    }
}
