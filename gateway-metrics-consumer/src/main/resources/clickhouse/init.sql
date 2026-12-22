-- ClickHouse DDL for gateway-metrics-consumer (gateway.storage.mode=clickhouse).
-- Not executed by the application; apply it manually or through the deployment
-- pipeline, e.g.:
--   curl -sS 'http://localhost:8123/' --data-binary @clickhouse/init.sql
--
-- Idempotency: both tables use ReplacingMergeTree(occurred_at) with ORDER BY
-- event_id. Replaying the same event_id inserts a new row, but background
-- merges keep only the version with the highest occurred_at for each event_id.
-- The query API reads with FINAL so duplicate rows are already collapsed at
-- query time, which makes duplicate HTTP/Kafka deliveries harmless.

CREATE DATABASE IF NOT EXISTS agent_gateway;

CREATE TABLE IF NOT EXISTS agent_gateway.usage_events
(
    event_id       String,
    occurred_at    DateTime64(3),
    tenant_id      String,
    key_id         Nullable(String),
    agent_id       Nullable(String),
    model          Nullable(String),
    route          Nullable(String),
    method         Nullable(String),
    path           Nullable(String),
    status         UInt16,
    stream         UInt8,
    input_tokens   UInt64,
    output_tokens  UInt64,
    total_tokens   UInt64,
    tool_calls     UInt32,
    ttft_ms        Nullable(UInt32),
    duration_ms    UInt64,
    trace_id       Nullable(String),
    error_code     Nullable(String),
    degraded       UInt8,
    hitl           UInt8,
    ingested_at    DateTime64(3) DEFAULT now64(3),
    INDEX idx_usage_tenant_id tenant_id TYPE bloom_filter(0.01) GRANULARITY 4,
    INDEX idx_usage_occurred_at occurred_at TYPE minmax GRANULARITY 4
)
ENGINE = ReplacingMergeTree(occurred_at)
ORDER BY (event_id)
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS agent_gateway.audit_events
(
    event_id       String,
    occurred_at    DateTime64(3),
    tenant_id      String,
    actor          Nullable(String),
    action         Nullable(String),
    resource_type  Nullable(String),
    resource_id    Nullable(String),
    detail         Nullable(String),
    trace_id       Nullable(String),
    severity       Nullable(String),
    ingested_at    DateTime64(3) DEFAULT now64(3),
    INDEX idx_audit_tenant_id tenant_id TYPE bloom_filter(0.01) GRANULARITY 4,
    INDEX idx_audit_occurred_at occurred_at TYPE minmax GRANULARITY 4
)
ENGINE = ReplacingMergeTree(occurred_at)
ORDER BY (event_id)
SETTINGS index_granularity = 8192;
