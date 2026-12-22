package io.agentgateway.dataplane.support;

public final class GatewayAttributes {

    public static final String TRACE_ID = "gateway.traceId";
    public static final String TRACE_PARENT = "gateway.traceParent";
    public static final String REQUEST_ID = "gateway.requestId";
    public static final String START_NANOS = "gateway.startNanos";
    public static final String CLIENT_IP = "gateway.clientIp";

    private GatewayAttributes() {
    }
}
