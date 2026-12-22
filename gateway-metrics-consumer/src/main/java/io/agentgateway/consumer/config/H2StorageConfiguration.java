package io.agentgateway.consumer.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.H2AnalyticsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * H2 mode (default): a dedicated H2 DataSource is created manually because
 * Spring Boot's DataSourceAutoConfiguration is excluded. The schema in
 * {@code db/h2-schema.sql} is executed at startup, so no migration tool is
 * required.
 */
@Configuration
@ConditionalOnProperty(prefix = "gateway.storage", name = "mode", havingValue = "h2", matchIfMissing = true)
public class H2StorageConfiguration {

    private static final Logger log = LoggerFactory.getLogger(H2StorageConfiguration.class);
    private static final String DEFAULT_URL = "jdbc:h2:file:./data/analytics;MODE=MySQL;AUTO_SERVER=TRUE";

    @Bean
    public DataSource analyticsDataSource(Environment environment) {
        String url = environment.getProperty("spring.datasource.url", DEFAULT_URL);
        ensureParentDirectory(url);
        String maxPoolSize = environment.getProperty("spring.datasource.hikari.maximum-pool-size", "5");
        HikariConfig config = new HikariConfig();
        config.setPoolName("analytics-h2");
        config.setJdbcUrl(url);
        config.setDriverClassName("org.h2.Driver");
        config.setUsername(environment.getProperty("spring.datasource.username", "sa"));
        config.setPassword(environment.getProperty("spring.datasource.password", ""));
        config.setMaximumPoolSize(Integer.parseInt(maxPoolSize));
        config.setConnectionTimeout(5000);
        log.info("Using H2 analytics store at {}", url);
        return new HikariDataSource(config);
    }

    @Bean
    public AnalyticsStore analyticsStore(DataSource analyticsDataSource) {
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(new ClassPathResource("db/h2-schema.sql"));
        populator.setSqlScriptEncoding(StandardCharsets.UTF_8.name());
        DatabasePopulatorUtils.execute(populator, analyticsDataSource);
        log.info("H2 analytics schema initialized");
        return new H2AnalyticsStore(new JdbcTemplate(analyticsDataSource));
    }

    /**
     * H2 creates the database file but not necessarily its parent directory, so
     * {@code ./data/analytics} gets a created {@code ./data} folder up front.
     */
    private static void ensureParentDirectory(String jdbcUrl) {
        String prefix = "jdbc:h2:file:";
        if (jdbcUrl == null || !jdbcUrl.startsWith(prefix)) {
            return;
        }
        String path = jdbcUrl.substring(prefix.length());
        int optionsStart = path.indexOf(';');
        if (optionsStart >= 0) {
            path = path.substring(0, optionsStart);
        }
        if (path.isBlank() || path.startsWith("~")) {
            return;
        }
        try {
            Path parent = Path.of(path).toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (RuntimeException | IOException failure) {
            log.warn("Could not pre-create parent directory for H2 file {}: {}", path, failure.toString());
        }
    }
}
