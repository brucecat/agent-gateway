package io.agentgateway.consumer.storage;

/**
 * Raised when the analytics store (H2 or ClickHouse) cannot read or write data.
 * Callers count it and map it to a retryable error; it must never be swallowed.
 */
public class AnalyticsStoreException extends RuntimeException {

    public AnalyticsStoreException(String message) {
        super(message);
    }

    public AnalyticsStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
