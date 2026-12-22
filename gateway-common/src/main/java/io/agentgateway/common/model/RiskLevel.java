package io.agentgateway.common.model;

public enum RiskLevel {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL;

    public boolean atLeast(RiskLevel threshold) {
        return this.ordinal() >= threshold.ordinal();
    }
}
