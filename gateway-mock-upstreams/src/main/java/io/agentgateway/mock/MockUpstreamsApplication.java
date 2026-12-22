package io.agentgateway.mock;

import io.agentgateway.mock.config.MockFaultProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(MockFaultProperties.class)
public class MockUpstreamsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockUpstreamsApplication.class, args);
    }
}
