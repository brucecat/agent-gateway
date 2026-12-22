package io.agentgateway.dataplane.support;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TraceSupport {

    private static final Pattern SAFE_TRACE = Pattern.compile("[A-Za-z0-9._:-]{1,80}");
    private static final Pattern TRACEPARENT =
            Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$");

    private TraceSupport() {
    }

    public static TraceIds resolve(String traceIdHeader, String traceParentHeader) {
        String traceId = null;
        String traceParent = null;
        if (traceParentHeader != null) {
            Matcher matcher = TRACEPARENT.matcher(traceParentHeader.trim());
            if (matcher.matches() && !"00000000000000000000000000000000".equals(matcher.group(1))) {
                traceParent = traceParentHeader.trim();
                traceId = matcher.group(1);
            }
        }
        if (traceIdHeader != null && SAFE_TRACE.matcher(traceIdHeader.trim()).matches()) {
            traceId = traceIdHeader.trim();
        }
        if (traceId == null) {
            traceId = randomHex(32);
        }
        if (traceParent == null) {
            String otelTraceId = traceId.matches("[0-9a-f]{32}") ? traceId : randomHex(32);
            traceParent = "00-" + otelTraceId + "-" + randomHex(16) + "-01";
        }
        return new TraceIds(traceId, traceParent);
    }

    public static String randomHex(int length) {
        String hex = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        return hex.substring(0, Math.min(length, hex.length()));
    }

    public record TraceIds(String traceId, String traceParent) {
    }
}
