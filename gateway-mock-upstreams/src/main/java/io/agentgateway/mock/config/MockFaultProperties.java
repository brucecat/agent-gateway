package io.agentgateway.mock.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Timing used by fault injection. The defaults keep timeout faults slower than
 * a typical five-second downstream timeout so that the gateway's own timeout
 * handling can be exercised.
 */
@ConfigurationProperties(prefix = "mock.fault")
public class MockFaultProperties {

    private long timeoutDelayMs = 5_200;
    private long slowDelayMs = 1_000;

    public long getTimeoutDelayMs() {
        return timeoutDelayMs;
    }

    public void setTimeoutDelayMs(long timeoutDelayMs) {
        this.timeoutDelayMs = timeoutDelayMs;
    }

    public long getSlowDelayMs() {
        return slowDelayMs;
    }

    public void setSlowDelayMs(long slowDelayMs) {
        this.slowDelayMs = slowDelayMs;
    }
}
