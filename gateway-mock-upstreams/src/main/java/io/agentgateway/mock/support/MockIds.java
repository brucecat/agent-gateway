package io.agentgateway.mock.support;

import java.util.UUID;

public final class MockIds {

    private MockIds() {
    }

    public static String newTraceId() {
        return newId("trace-");
    }

    public static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "");
    }
}
