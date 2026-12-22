package io.agentgateway.controlplane.support;

import org.slf4j.MDC;

import java.util.UUID;
import java.util.regex.Pattern;

public final class TraceContext {

    public static final String TRACE_ID_ATTR = "gateway.traceId";
    public static final String MDC_KEY = "traceId";

    private static final Pattern SAFE_TRACE = Pattern.compile("[A-Za-z0-9._:-]{1,80}");

    private TraceContext() {
    }

    public static String sanitizeOrCreate(String candidate) {
        if (candidate != null && SAFE_TRACE.matcher(candidate).matches()) {
            return candidate;
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String currentTraceId() {
        String value = MDC.get(MDC_KEY);
        return value == null ? "unknown" : value;
    }
}
