package io.agentgateway.common.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Data;

import java.util.Set;

/**
 * Effective gateway policy. A global policy is the baseline; a tenant policy is a
 * partial overlay, quota templates fill the quota dimensions, and the merged
 * result is what the data plane sees in its configuration snapshot.
 *
 * <p>A zero value means "unlimited" for quota dimensions. Time values are
 * milliseconds unless their name says otherwise.</p>
 */
@Data
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
public class PolicyConfig {

    /** Global limit across all tenants; only meaningful in the global policy. */
    private int globalQpsLimit = 1000;

    private int qpsLimit = 20;
    private long dailyRequestLimit = 100_000;
    private long dailyTokenLimit = 5_000_000;
    private int maxSseConnections = 50;
    private int tokenReservationMaxOutput = 1024;

    private boolean queueOnRateLimit = false;
    private int queueMaxWaitMs = 2000;

    private int connectTimeoutMs = 3000;
    private int firstTokenTimeoutMs = 30_000;
    private int requestTimeoutMs = 120_000;

    private boolean circuitEnabled = true;
    private int circuitWindowSeconds = 10;
    private int circuitMinRequests = 20;
    private double circuitErrorRateThreshold = 0.3;
    private int circuitConsecutiveFailures = 20;
    private int circuitOpenSeconds = 30;
    private int circuitHalfOpenProbes = 2;

    private boolean modelFallbackEnabled = true;
    private boolean agentFallbackEnabled = true;
    private boolean hitlEnabled = false;
    private String hitlRiskThreshold = "CRITICAL";
    private boolean failOpenOnStoreError = true;

    /** Fields a tenant policy overlay is not allowed to change. */
    public static final Set<String> GLOBAL_ONLY_FIELDS = Set.of(
            "global_qps_limit",
            "connect_timeout_ms",
            "fail_open_on_store_error"
    );

    /** Fields accepted in a tenant policy overlay (snake_case wire names). */
    public static final Set<String> TENANT_OVERRIDABLE_FIELDS = Set.of(
            "qps_limit",
            "daily_request_limit",
            "daily_token_limit",
            "max_sse_connections",
            "token_reservation_max_output",
            "queue_on_rate_limit",
            "queue_max_wait_ms",
            "first_token_timeout_ms",
            "request_timeout_ms",
            "circuit_enabled",
            "circuit_window_seconds",
            "circuit_min_requests",
            "circuit_error_rate_threshold",
            "circuit_consecutive_failures",
            "circuit_open_seconds",
            "circuit_half_open_probes",
            "model_fallback_enabled",
            "agent_fallback_enabled",
            "hitl_enabled",
            "hitl_risk_threshold"
    );

    public PolicyConfig copy() {
        PolicyConfig copy = new PolicyConfig();
        copy.globalQpsLimit = globalQpsLimit;
        copy.qpsLimit = qpsLimit;
        copy.dailyRequestLimit = dailyRequestLimit;
        copy.dailyTokenLimit = dailyTokenLimit;
        copy.maxSseConnections = maxSseConnections;
        copy.tokenReservationMaxOutput = tokenReservationMaxOutput;
        copy.queueOnRateLimit = queueOnRateLimit;
        copy.queueMaxWaitMs = queueMaxWaitMs;
        copy.connectTimeoutMs = connectTimeoutMs;
        copy.firstTokenTimeoutMs = firstTokenTimeoutMs;
        copy.requestTimeoutMs = requestTimeoutMs;
        copy.circuitEnabled = circuitEnabled;
        copy.circuitWindowSeconds = circuitWindowSeconds;
        copy.circuitMinRequests = circuitMinRequests;
        copy.circuitErrorRateThreshold = circuitErrorRateThreshold;
        copy.circuitConsecutiveFailures = circuitConsecutiveFailures;
        copy.circuitOpenSeconds = circuitOpenSeconds;
        copy.circuitHalfOpenProbes = circuitHalfOpenProbes;
        copy.modelFallbackEnabled = modelFallbackEnabled;
        copy.agentFallbackEnabled = agentFallbackEnabled;
        copy.hitlEnabled = hitlEnabled;
        copy.hitlRiskThreshold = hitlRiskThreshold;
        copy.failOpenOnStoreError = failOpenOnStoreError;
        return copy;
    }

    public void validate() {
        requireNonNegative("global_qps_limit", globalQpsLimit);
        requireNonNegative("qps_limit", qpsLimit);
        requireNonNegative("daily_request_limit", dailyRequestLimit);
        requireNonNegative("daily_token_limit", dailyTokenLimit);
        requireNonNegative("max_sse_connections", maxSseConnections);
        if (tokenReservationMaxOutput <= 0) {
            throw new IllegalArgumentException("token_reservation_max_output must be positive");
        }
        requireNonNegative("queue_max_wait_ms", queueMaxWaitMs);
        if (queueOnRateLimit && queueMaxWaitMs <= 0) {
            throw new IllegalArgumentException("queue_max_wait_ms must be positive when queue_on_rate_limit is enabled");
        }
        requireAtLeast("connect_timeout_ms", connectTimeoutMs, 100);
        requireAtLeast("first_token_timeout_ms", firstTokenTimeoutMs, 100);
        requireAtLeast("request_timeout_ms", requestTimeoutMs, 100);
        if (firstTokenTimeoutMs > requestTimeoutMs) {
            throw new IllegalArgumentException("first_token_timeout_ms cannot exceed request_timeout_ms");
        }
        requireAtLeast("circuit_window_seconds", circuitWindowSeconds, 1);
        requireAtLeast("circuit_min_requests", circuitMinRequests, 1);
        if (circuitErrorRateThreshold <= 0 || circuitErrorRateThreshold > 1) {
            throw new IllegalArgumentException("circuit_error_rate_threshold must be in (0, 1]");
        }
        requireAtLeast("circuit_consecutive_failures", circuitConsecutiveFailures, 1);
        requireAtLeast("circuit_open_seconds", circuitOpenSeconds, 1);
        requireAtLeast("circuit_half_open_probes", circuitHalfOpenProbes, 1);
        try {
            RiskLevel.valueOf(hitlRiskThreshold);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("hitl_risk_threshold must be one of LOW, MEDIUM, HIGH, CRITICAL");
        }
    }

    private static void requireNonNegative(String name, long value) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " cannot be negative");
        }
    }

    private static void requireAtLeast(String name, int value, int min) {
        if (value < min) {
            throw new IllegalArgumentException(name + " must be at least " + min);
        }
    }
}
