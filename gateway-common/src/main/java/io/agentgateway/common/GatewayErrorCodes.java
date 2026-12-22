package io.agentgateway.common;

public final class GatewayErrorCodes {

    public static final String MISSING_CREDENTIALS = "MISSING_CREDENTIALS";
    public static final String INVALID_KEY = "INVALID_KEY";
    public static final String KEY_DISABLED = "KEY_DISABLED";
    public static final String KEY_REVOKED = "KEY_REVOKED";
    public static final String KEY_EXPIRED = "KEY_EXPIRED";
    public static final String TENANT_MISMATCH = "TENANT_MISMATCH";
    public static final String TENANT_DISABLED = "TENANT_DISABLED";
    public static final String IP_NOT_ALLOWED = "IP_NOT_ALLOWED";
    public static final String KEY_SCOPE_DENIED = "KEY_SCOPE_DENIED";
    public static final String AGENT_NOT_ALLOWED = "AGENT_NOT_ALLOWED";
    public static final String AGENT_NOT_FOUND = "AGENT_NOT_FOUND";
    public static final String TOOL_NOT_ALLOWED = "TOOL_NOT_ALLOWED";
    public static final String TOOL_NOT_ALLOWED_FOR_AGENT = "TOOL_NOT_ALLOWED_FOR_AGENT";
    public static final String TOOL_NOT_FOUND = "TOOL_NOT_FOUND";
    public static final String MODEL_NOT_ALLOWED = "MODEL_NOT_ALLOWED";
    public static final String MODEL_NOT_FOUND = "MODEL_NOT_FOUND";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String DAILY_REQUEST_QUOTA_EXCEEDED = "DAILY_REQUEST_QUOTA_EXCEEDED";
    public static final String DAILY_TOKEN_QUOTA_EXCEEDED = "DAILY_TOKEN_QUOTA_EXCEEDED";
    public static final String SSE_CONNECTION_LIMIT_EXCEEDED = "SSE_CONNECTION_LIMIT_EXCEEDED";
    public static final String CIRCUIT_OPEN = "CIRCUIT_OPEN";
    public static final String TENANT_CIRCUIT_OPEN = "TENANT_CIRCUIT_OPEN";
    public static final String UPSTREAM_ERROR = "UPSTREAM_ERROR";
    public static final String CLIENT_CANCELLED = "CLIENT_CANCELLED";
    public static final String UPSTREAM_TIMEOUT = "UPSTREAM_TIMEOUT";
    public static final String FIRST_TOKEN_TIMEOUT = "FIRST_TOKEN_TIMEOUT";
    public static final String QUOTA_STORE_UNAVAILABLE = "QUOTA_STORE_UNAVAILABLE";
    public static final String AUTH_SERVICE_UNAVAILABLE = "AUTH_SERVICE_UNAVAILABLE";
    public static final String CONFIG_NOT_READY = "CONFIG_NOT_READY";
    public static final String PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE";
    public static final String HTTPS_REQUIRED = "HTTPS_REQUIRED";
    public static final String INVALID_INPUT = "INVALID_INPUT";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";
    public static final String REVIEW_PENDING = "REVIEW_PENDING";

    private GatewayErrorCodes() {
    }
}
