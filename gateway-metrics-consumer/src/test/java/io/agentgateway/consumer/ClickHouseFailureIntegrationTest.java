package io.agentgateway.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.storage.AnalyticsStore;
import io.agentgateway.consumer.storage.ClickHouseAnalyticsStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ClickHouse mode wiring and failure surfacing: the store is a
 * ClickHouseAnalyticsStore, no H2 DataSource is created, and a connection
 * failure produces a 503 with the error envelope while incrementing
 * {@code store_failures_total} for both ingest and query paths.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "gateway.storage.mode=clickhouse",
                "gateway.storage.clickhouse.url=http://127.0.0.1:1",
                "gateway.storage.clickhouse.connect-timeout=300ms",
                "gateway.storage.clickhouse.request-timeout=1s",
                "gateway.internal-token=ch-internal-token",
                "gateway.admin-token=ch-admin-token"
        })
@ActiveProfiles("test")
@AutoConfigureObservability
class ClickHouseFailureIntegrationTest {

    private static final String INTERNAL_TOKEN = "ch-internal-token";
    private static final String ADMIN_TOKEN = "ch-admin-token";

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApplicationContext context;

    @Test
    void clickHouseModeUsesClickHouseStoreAndCreatesNoH2DataSource() {
        assertThat(context.getBean(AnalyticsStore.class)).isInstanceOf(ClickHouseAnalyticsStore.class);
        assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
    }

    @Test
    void unavailableClickHouseReturns503AndIncrementsStoreFailureCounter() throws Exception {
        double storeFailuresBefore = metricValue(prometheus(), "agent_gateway_consumer_store_failures_total");
        double usageEventsBefore = metricValue(prometheus(), "agent_gateway_consumer_usage_events_total");
        double ingestFailuresBefore = metricValue(prometheus(), "agent_gateway_consumer_ingest_failures_total");

        UsageEvent event = new UsageEvent("ch-fail-" + UUID.randomUUID(), Instant.now(), "tenant-ch",
                "key-1", "agent-1", "gpt-4o", "/v1/chat", "POST", "/v1/chat", 200, false, 10, 5, 15, 0,
                50L, 400L, "trace-ch", null, false, false);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Internal-Token", INTERNAL_TOKEN);
        ResponseEntity<String> ingest = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(event), headers), String.class);
        assertThat(ingest.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        JsonNode ingestError = objectMapper.readTree(ingest.getBody()).path("error");
        assertThat(ingestError.path("code").asText()).isEqualTo("STORAGE_UNAVAILABLE");
        assertThat(ingestError.path("message").asText()).isNotBlank();

        HttpHeaders adminHeaders = new HttpHeaders();
        adminHeaders.set("X-Admin-Token", ADMIN_TOKEN);
        ResponseEntity<String> query = rest.exchange("/analytics/v1/usage/recent?tenant_id=tenant-ch",
                HttpMethod.GET, new HttpEntity<>(adminHeaders), String.class);
        assertThat(query.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(objectMapper.readTree(query.getBody()).path("error").path("code").asText())
                .isEqualTo("STORAGE_UNAVAILABLE");

        String prometheus = prometheus();
        assertThat(metricValue(prometheus, "agent_gateway_consumer_store_failures_total"))
                .isEqualTo(storeFailuresBefore + 2.0);
        // Storage failures happen after validation: the event is not counted as
        // accepted and not counted as an ingest (validation) failure.
        assertThat(metricValue(prometheus, "agent_gateway_consumer_usage_events_total")).isEqualTo(usageEventsBefore);
        assertThat(metricValue(prometheus, "agent_gateway_consumer_ingest_failures_total"))
                .isEqualTo(ingestFailuresBefore);
    }

    @Test
    void missingInternalTokenStillReturns401WithoutTouchingClickHouse() throws Exception {
        double storeFailuresBefore = metricValue(prometheus(), "agent_gateway_consumer_store_failures_total");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> response = rest.exchange("/internal/v1/events/usage", HttpMethod.POST,
                new HttpEntity<>("{}", headers), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(objectMapper.readTree(response.getBody()).path("error").path("code").asText())
                .isEqualTo("UNAUTHORIZED");
        assertThat(metricValue(prometheus(), "agent_gateway_consumer_store_failures_total"))
                .isEqualTo(storeFailuresBefore);
    }

    private String prometheus() {
        ResponseEntity<String> response = rest.getForEntity("/actuator/prometheus", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private static double metricValue(String prometheus, String series) {
        assertThat(prometheus).isNotNull();
        return Arrays.stream(prometheus.split("\n"))
                .filter(line -> line.startsWith(series + " "))
                .map(line -> line.substring(series.length() + 1).trim())
                .mapToDouble(Double::parseDouble)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Prometheus series not found: " + series));
    }
}
