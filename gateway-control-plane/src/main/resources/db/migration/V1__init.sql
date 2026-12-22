CREATE TABLE quota_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    qps_limit INT NOT NULL,
    daily_request_limit BIGINT NOT NULL,
    daily_token_limit BIGINT NOT NULL,
    max_sse_connections INT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_quota_template_name UNIQUE (name)
);

CREATE TABLE tenant (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    tenant_name VARCHAR(200) NOT NULL,
    status VARCHAR(20) NOT NULL,
    contact_email VARCHAR(255),
    quota_template_id BIGINT,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_tenant_tenant_id UNIQUE (tenant_id),
    CONSTRAINT fk_tenant_quota_template FOREIGN KEY (quota_template_id) REFERENCES quota_template (id)
);

CREATE TABLE gateway_policy (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    policy_key VARCHAR(128) NOT NULL,
    scope VARCHAR(20) NOT NULL,
    tenant_id VARCHAR(64),
    config_json LONGTEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_gateway_policy_key UNIQUE (policy_key)
);

CREATE TABLE tenant_permission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    resource_type VARCHAR(20) NOT NULL,
    resource_id VARCHAR(100) NOT NULL,
    CONSTRAINT uk_tenant_permission UNIQUE (tenant_id, resource_type, resource_id),
    CONSTRAINT fk_tenant_permission_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id)
);

CREATE INDEX idx_tenant_permission_tenant ON tenant_permission (tenant_id);

CREATE TABLE api_key (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    name VARCHAR(120) NOT NULL,
    key_prefix VARCHAR(32) NOT NULL,
    access_key_hash CHAR(64) NOT NULL,
    secret_hash CHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL,
    expires_at TIMESTAMP,
    ip_whitelist VARCHAR(2000),
    created_at TIMESTAMP NOT NULL,
    last_used_at TIMESTAMP,
    revoked_at TIMESTAMP,
    rotated_from_id BIGINT,
    CONSTRAINT uk_api_key_hash UNIQUE (access_key_hash),
    CONSTRAINT fk_api_key_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id)
);

CREATE INDEX idx_api_key_tenant ON api_key (tenant_id);

CREATE TABLE api_key_scope (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    api_key_id BIGINT NOT NULL,
    resource_type VARCHAR(20) NOT NULL,
    resource_id VARCHAR(100) NOT NULL,
    CONSTRAINT uk_api_key_scope UNIQUE (api_key_id, resource_type, resource_id),
    CONSTRAINT fk_api_key_scope_key FOREIGN KEY (api_key_id) REFERENCES api_key (id) ON DELETE CASCADE
);

CREATE INDEX idx_api_key_scope_key ON api_key_scope (api_key_id);

CREATE TABLE agent_route (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64),
    agent_id VARCHAR(100) NOT NULL,
    upstream_url VARCHAR(1000) NOT NULL,
    stream_url VARCHAR(1000),
    fallback_url VARCHAR(1000),
    fallback_stream_url VARCHAR(1000),
    ws_url VARCHAR(1000),
    fallback_ws_url VARCHAR(1000),
    weight INT NOT NULL,
    enabled BOOLEAN NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_agent_route_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id)
);

CREATE INDEX idx_agent_route_lookup ON agent_route (tenant_id, agent_id);

CREATE TABLE model_route (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    model_name VARCHAR(100) NOT NULL,
    upstream_url VARCHAR(1000) NOT NULL,
    weight INT NOT NULL,
    enabled BOOLEAN NOT NULL,
    fallback_model VARCHAR(100),
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_model_route_model ON model_route (model_name);

CREATE TABLE tool_route (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tool_name VARCHAR(100) NOT NULL,
    upstream_url VARCHAR(1000) NOT NULL,
    risk_level VARCHAR(20) NOT NULL,
    enabled BOOLEAN NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_tool_route_tool ON tool_route (tool_name);

CREATE TABLE agent_tool_grant (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64),
    agent_id VARCHAR(100) NOT NULL,
    tool_name VARCHAR(100) NOT NULL,
    CONSTRAINT uk_agent_tool_grant UNIQUE (tenant_id, agent_id, tool_name),
    CONSTRAINT fk_agent_tool_grant_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id)
);

CREATE INDEX idx_agent_tool_grant_lookup ON agent_tool_grant (tenant_id, agent_id);

CREATE TABLE audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64),
    actor VARCHAR(120) NOT NULL,
    action VARCHAR(100) NOT NULL,
    resource_type VARCHAR(60),
    resource_id VARCHAR(200),
    detail TEXT,
    trace_id VARCHAR(100),
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_audit_log_created ON audit_log (created_at);
CREATE INDEX idx_audit_log_tenant ON audit_log (tenant_id, created_at);

CREATE TABLE config_state (
    id BIGINT PRIMARY KEY,
    version BIGINT NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

CREATE TABLE config_snapshot (
    version BIGINT PRIMARY KEY,
    payload LONGTEXT NOT NULL,
    checksum CHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL
);
