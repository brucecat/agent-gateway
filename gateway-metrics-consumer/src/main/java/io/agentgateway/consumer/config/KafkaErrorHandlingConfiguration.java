package io.agentgateway.consumer.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Analytics storage is the durable sink for metering events, so a store outage
 * must block the partition instead of letting the default error handler skip
 * the record after its bounded retries. Poison-pill JSON/validation errors are
 * treated as non-retryable and are logged/skipped so one bad record cannot wedge
 * a partition forever.
 */
@Configuration
@ConditionalOnProperty(prefix = "gateway.kafka", name = "enabled", havingValue = "true")
public class KafkaErrorHandlingConfiguration {

    @Bean
    public CommonErrorHandler metricsConsumerErrorHandler() {
        DefaultErrorHandler handler = new DefaultErrorHandler(new FixedBackOff(2_000L, Long.MAX_VALUE));
        handler.addNotRetryableExceptions(IllegalArgumentException.class, JsonProcessingException.class);
        handler.setLogLevel(org.springframework.kafka.KafkaException.Level.WARN);
        return handler;
    }
}
