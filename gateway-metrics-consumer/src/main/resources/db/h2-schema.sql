-- H2 schema for gateway-metrics-consumer (H2 mode). Executed at startup by
-- H2StorageConfiguration; statements are idempotent.

CREATE TABLE IF NOT EXISTS usage_event (
    event_id       VARCHAR(512)  NOT NULL,
    occurred_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    tenant_id      VARCHAR(255)  NOT NULL,
    key_id         VARCHAR(255),
    agent_id       VARCHAR(255),
    model          VARCHAR(255),
    route          VARCHAR(1024),
    method         VARCHAR(32),
    path           VARCHAR(2048),
    status         INT           NOT NULL,
    stream         BOOLEAN       NOT NULL DEFAULT FALSE,
    input_tokens   BIGINT        NOT NULL DEFAULT 0,
    output_tokens  BIGINT        NOT NULL DEFAULT 0,
    total_tokens   BIGINT        NOT NULL DEFAULT 0,
    tool_calls     INT           NOT NULL DEFAULT 0,
    ttft_ms        BIGINT,
    duration_ms    BIGINT        NOT NULL DEFAULT 0,
    trace_id       VARCHAR(255),
    error_code     VARCHAR(255),
    degraded       BOOLEAN       NOT NULL DEFAULT FALSE,
    hitl           BOOLEAN       NOT NULL DEFAULT FALSE,
    ingested_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_usage_event PRIMARY KEY (event_id)
);

CREATE INDEX IF NOT EXISTS idx_usage_event_tenant_time
    ON usage_event (tenant_id, occurred_at);
CREATE INDEX IF NOT EXISTS idx_usage_event_time
    ON usage_event (occurred_at);

CREATE TABLE IF NOT EXISTS audit_event (
    event_id       VARCHAR(512)  NOT NULL,
    occurred_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    tenant_id      VARCHAR(255)  NOT NULL,
    actor          VARCHAR(255),
    action         VARCHAR(255),
    resource_type  VARCHAR(255),
    resource_id    VARCHAR(1024),
    detail         CLOB,
    trace_id       VARCHAR(255),
    severity       VARCHAR(64),
    ingested_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_audit_event PRIMARY KEY (event_id)
);

CREATE INDEX IF NOT EXISTS idx_audit_event_tenant_time
    ON audit_event (tenant_id, occurred_at);
CREATE INDEX IF NOT EXISTS idx_audit_event_time
    ON audit_event (occurred_at);
