# API Reference

## 1. 公共约定

### 1.1 基址

- 边缘入口（APISIX）：`http://<host>:9080`（默认）
- 数据面直连：`http://<host>:8080`
- 控制面：`http://<host>:8081`
- 指标消费/查询：`http://<host>:8082`

### 1.2 客户端鉴权头

```http
X-Tenant-Id: t-10001
X-Access-Key: ak_xxx
X-Trace-Id: trace-xxx        (可选)
```

`Authorization: Bearer <access_key>` 可作为 `X-Access-Key` 的替代；`X-Tenant-Id` 仍必填。`X-Tenant-Id` 必须与 Key 所属租户一致，否则 401 `TENANT_MISMATCH`。

### 1.3 错误体

所有 HTTP 错误使用统一 envelope：

```json
{
  "error": {
    "code": "RATE_LIMITED",
    "message": "Rate limit exceeded",
    "trace_id": "trace-xxx",
    "retry_after_seconds": 1,
    "details": {}
  }
}
```

常见状态与错误码：

| HTTP | code | 触发 |
| --- | --- | --- |
| 400 | `INVALID_INPUT` / `INVALID_NAME` / `INVALID_POLICY` 等 | 参数 / JSON / 策略校验失败 |
| 401 | `MISSING_CREDENTIALS` / `INVALID_KEY` / `TENANT_MISMATCH` | 缺少、未知或租户不匹配的 Key |
| 403 | `KEY_DISABLED` / `KEY_EXPIRED` / `KEY_REVOKED` / `TENANT_DISABLED` / `IP_NOT_ALLOWED` / `*_NOT_ALLOWED` / `KEY_SCOPE_DENIED` / `TOOL_NOT_ALLOWED_FOR_AGENT` | 鉴权后权限或租户状态问题 |
| 404 | `AGENT_NOT_FOUND` / `MODEL_NOT_FOUND` / `TOOL_NOT_FOUND` / `TENANT_NOT_FOUND` 等 | 未配置对应路由或资源 |
| 413 | `PAYLOAD_TOO_LARGE` | 请求体超过上限 |
| 426 | `HTTPS_REQUIRED` | 开启强制 HTTPS 且请求不是 HTTPS |
| 429 | `RATE_LIMITED` / `DAILY_REQUEST_QUOTA_EXCEEDED` / `DAILY_TOKEN_QUOTA_EXCEEDED` / `SSE_CONNECTION_LIMIT_EXCEEDED` | 限流或配额 |
| 502 | `UPSTREAM_ERROR` | 上游 5xx / 连接失败 |
| 503 | `CIRCUIT_OPEN` / `TENANT_CIRCUIT_OPEN` / `AUTH_SERVICE_UNAVAILABLE` / `QUOTA_STORE_UNAVAILABLE` / `CONFIG_NOT_READY` | 熔断、依赖不可用 |
| 504 | `UPSTREAM_TIMEOUT` / `FIRST_TOKEN_TIMEOUT` | 超时 |

限流/配额类 429 会带 `Retry-After`；流式请求在响应已提交后的错误会以 `event: error` 推送。

## 2. 客户端 API

### 2.1 Agent 非流式

`POST /v1/agent/run`

```json
{
  "agent_id": "support-bot",
  "input": "How do I reset my password?",
  "messages": [{"role": "user", "content": "..."}],
  "model": "gpt-4o-mini",
  "session_id": "s-1",
  "max_tokens": 128,
  "metadata": {"channel": "web"}
}
```

- `input` 与 `messages` 至少一个非空；`messages` 为可选上下文；
- `model` 可选，提供时会校验租户/Key 的模型权限；
- 转发到 Agent 上游的 canonical body 会注入 `tenant_id`、`agent_id`、`trace_id`，透传 `input/messages/model/session_id/metadata/max_tokens`；
- 成功响应保持上游 JSON；usage 从响应中提取，缺失时估算。响应头包含 `X-Gateway-Route`，fallback 时包含 `X-Gateway-Degraded: agent-fallback`。

示例响应（Mock 上游）：

```json
{
  "agent_id": "support-bot",
  "tenant_id": "t-10001",
  "trace_id": "trace-demo-1",
  "model": "gpt-4o-mini",
  "answer": "...",
  "usage": {"prompt_tokens": 6, "completion_tokens": 36, "total_tokens": 42},
  "tool_calls": [{"tool": "search_knowledge", "arguments": {"query": "..."}}],
  "degraded": false
}
```

### 2.2 Agent SSE 流式

`GET /v1/agent/stream?agent_id=...&input=...&model=...&max_tokens=...&session_id=...`

- `input` 或 `prompt` 二选一；`agent_id` 必填；
- 响应 `Content-Type: text/event-stream`；
- Mock 事件格式：`event: token` + `data: {"type":"delta","content":"..."}`，末尾 `event: usage` 和 `data: [DONE]`；
- 数据面透传上游事件，旁路读取 usage / error；不因解析而重编码；
- 首包在未提交响应前超时返回 504 JSON；已提交后超时/中断发送：

```text
event: error
data: {"error":{"code":"FIRST_TOKEN_TIMEOUT","message":"...","trace_id":"..."}}
```

- 成功/中断的 Token 结算策略见 [architecture.md](architecture.md)。

### 2.3 Agent WebSocket

`GET /v1/agent/ws?agent_id=...&input=...&model=...&max_tokens=...`

- 握手需要客户端鉴权头；升级后连接跟随上游 `/ws`；
- 帧透传，不修改内容；文本帧会被旁路解析 usage；
- Mock 上游每收到客户端消息，返回若干 `{"type":"delta","content":"..."}`，最后 `{"type":"usage","usage":{...}}`；
- 客户端异常断开、上游错误或超时释放配额并记录失败；正常关闭后结算。

### 2.4 工具调用

`POST /v1/tool/call`

```json
{
  "agent_id": "ops-bot",
  "tool_name": "delete_account",
  "arguments": {"account_id": "a1"}
}
```

校验链：租户 `allowed_tools` → Key scope → Agent tool grant → 工具路由存在。  
如果租户开启 HITL 且工具风险等级达到阈值，网关改为 POST HITL 地址，返回上游 202（Mock 返回 `PENDING_REVIEW`），不会调用真实工具。  
高风险（HIGH/CRITICAL）成功调用会发审计事件；`X-Gateway-HITL: true` 表示走了人工队列。

### 2.5 LLM 直接调用

`POST /v1/llm/chat/completions`

请求为 OpenAI Chat Completions 兼容 JSON：

```json
{
  "model": "gpt-4o",
  "messages": [{"role": "user", "content": "hello"}],
  "stream": false,
  "max_tokens": 128
}
```

- `stream=false`：返回上游 JSON；`X-Gateway-Model` 为实际模型；`X-Gateway-Degraded: model-fallback` 表示发生模型降级；
- `stream=true`：返回 SSE（OpenAI chunk + 末尾 usage chunk + `[DONE]`）；首字/整体超时同 Agent SSE；
- 模型路由按权重选择；主模型组全部失败时使用 `fallback_model`（需租户/Key 允许）；
- 模型路由/熔断对每个模型路由独立记录；租户级熔断独立于模型熔断。

### 2.6 配额信息

`GET /v1/quota/info`

```json
{
  "tenant_id": "t-10001",
  "date": "20261222",
  "qps_limit": 50,
  "global_qps_limit": 1000,
  "daily_request_limit": 100000,
  "daily_request_used": 10,
  "daily_request_remaining": 99990,
  "daily_token_limit": 5000000,
  "daily_token_used": 1234,
  "daily_token_reserved": 0,
  "daily_token_remaining": 4998766,
  "max_sse_connections": 100,
  "active_sse_connections": 0,
  "server_time": "2026-12-22T04:00:00Z"
}
```

该接口消耗 QPS，不占每日请求/Token 配额；`limit=0` 表示不限，`remaining=-1`。

## 3. 管理 API

鉴权：`X-Admin-Token: dev-admin-token`（生产务必通过环境变量覆盖）。

### 3.1 配额模板

- `GET /admin/v1/quota-templates`
- `POST /admin/v1/quota-templates`
  ```json
  {"name":"pro","description":"Production","qps_limit":50,"daily_request_limit":100000,"daily_token_limit":5000000,"max_sse_connections":100}
  ```
- `PUT /admin/v1/quota-templates/{id}`（同上 body）
- `DELETE /admin/v1/quota-templates/{id}`（被租户使用时 409）

### 3.2 租户

- `GET /admin/v1/tenants`、`GET /admin/v1/tenants/{tenantId}`
- `POST /admin/v1/tenants`
  ```json
  {
    "tenant_id": "t-10001",
    "tenant_name": "Acme AI",
    "contact_email": "ops@acme.example",
    "quota_template_name": "pro",
    "allowed_agents": ["support-bot"],
    "allowed_tools": ["search_knowledge"],
    "allowed_models": ["gpt-4o-mini"],
    "agent_allowed_tools": {"support-bot": ["search_knowledge"]}
  }
  ```
- `PATCH /admin/v1/tenants/{tenantId}`：`tenant_name` / `contact_email` / `status`（`ACTIVE|DISABLED`）/ `quota_template_name`
- `PUT /admin/v1/tenants/{tenantId}/permissions`：字段同创建时的权限部分，整批替换
- `PUT /admin/v1/tenants/{tenantId}/policy`：部分 JSON，覆盖租户可覆盖字段；空对象/删除接口可移除覆盖
- `DELETE /admin/v1/tenants/{tenantId}/policy`

可覆盖策略字段（全部为 snake_case）：

`qps_limit`, `daily_request_limit`, `daily_token_limit`, `max_sse_connections`, `token_reservation_max_output`, `queue_on_rate_limit`, `queue_max_wait_ms`, `first_token_timeout_ms`, `request_timeout_ms`, `circuit_enabled`, `circuit_window_seconds`, `circuit_min_requests`, `circuit_error_rate_threshold`, `circuit_consecutive_failures`, `circuit_open_seconds`, `circuit_half_open_probes`, `model_fallback_enabled`, `agent_fallback_enabled`, `hitl_enabled`, `hitl_risk_threshold` (`LOW|MEDIUM|HIGH|CRITICAL`).

全局字段（租户覆盖会被 400 `INVALID_POLICY_FIELD`）：`global_qps_limit`, `connect_timeout_ms`, `fail_open_on_store_error`。

### 3.3 密钥

- `GET /admin/v1/tenants/{tenantId}/keys`
- `POST /admin/v1/tenants/{tenantId}/keys`
  ```json
  {
    "name": "primary",
    "expires_at": "2027-01-01T00:00:00Z",
    "ip_whitelist": ["127.0.0.1/32", "10.0.0.0/8"],
    "allowed_agents": ["support-bot"],
    "allowed_tools": ["search_knowledge"],
    "allowed_models": ["gpt-4o-mini"]
  }
  ```
  空 scope 列表表示不额外限制；响应形如
  ```json
  {
    "key": {"id": 7, "name": "primary", "status": "ACTIVE", "key_prefix": "ak_live_", "expires_at": null},
    "access_key": "ak_...",
    "secret_key": "sk_...",
    "warning": "Store the secret now; it will not be shown again."
  }
  ```
  `access_key` / `secret_key` 仅在创建/轮换响应中出现一次。
- `POST /admin/v1/keys/{keyId}/rotate`：`{"name":"...","grace_seconds":60}`；返回新 Key，旧 Key 在宽限期后失效或立即 disabled
- `POST /admin/v1/keys/{keyId}/disable` / `enable` / `revoke`

### 3.4 路由

- Agent：`GET/POST /admin/v1/routes/agents`，`PUT/DELETE /admin/v1/routes/agents/{id}`
  ```json
  {
    "tenant_id": "t-10001",
    "agent_id": "support-bot",
    "upstream_url": "http://mock-upstreams:8089/agents/support-bot/run",
    "stream_url": "http://mock-upstreams:8089/agents/support-bot/stream",
    "fallback_url": "http://mock-upstreams:8089/agents/rag-fallback/run",
    "fallback_stream_url": "http://mock-upstreams:8089/agents/rag-fallback/stream",
    "ws_url": "ws://mock-upstreams:8089/agents/support-bot/ws",
    "fallback_ws_url": "ws://mock-upstreams:8089/agents/rag-fallback/ws",
    "weight": 100,
    "enabled": true
  }
  ```
  `tenant_id` 为空表示全局路由；存在租户专属路由时忽略全局路由。
- Model：`GET/POST /admin/v1/routes/models`，`PUT/DELETE /admin/v1/routes/models/{id}`
  ```json
  {"model_name":"gpt-4o","upstream_url":"http://mock-upstreams:8089/llm/chat/completions?provider=primary","weight":80,"enabled":true,"fallback_model":"gpt-4o-mini"}
  ```
- Tool：`GET/POST /admin/v1/routes/tools`，`PUT/DELETE /admin/v1/routes/tools/{id}`
  ```json
  {"tool_name":"delete_account","upstream_url":"http://mock-upstreams:8089/tools/delete_account/call","risk_level":"CRITICAL","enabled":true}
  ```

### 3.5 策略、审计、快照

- `GET /admin/v1/policies/global`：读取完整全局策略
- `PUT /admin/v1/policies/global`：提交完整 `PolicyConfig` JSON（所有字段见 `PolicyConfig`），校验后写入
- `GET /admin/v1/audit?tenant_id=&limit=50`：控制面 MySQL 审计（默认 50，最大 200）
- `POST /admin/v1/config/publish`：立即发布新版本；响应 `{"version":N,"published_at":"...","redis_published":true,"apisix_synced":true}`
- `GET /admin/v1/config/current`：最新快照 JSON

## 4. 内部 API

需要 `X-Internal-Token`（默认 `dev-internal-token`；生产通过环境变量覆盖）。

### 4.1 Key 自省

`POST /internal/v1/auth/introspect`

```json
{"access_key":"ak_xxx"}
```

响应始终 HTTP 200，调用方按 `authenticated`/`error_code` 决定 401/403：

```json
{
  "authenticated": true,
  "error_code": null,
  "tenant_id": "t-10001",
  "tenant_name": "Acme AI",
  "tenant_status": "ACTIVE",
  "key_id": 1,
  "key_name": "primary",
  "key_prefix": "ak_live_de",
  "allowed_agents": [],
  "allowed_tools": [],
  "allowed_models": [],
  "expires_at": null,
  "ip_whitelist": [],
  "server_time": "..."
}
```

`error_code` 可为 `INVALID_KEY` / `KEY_DISABLED` / `KEY_REVOKED` / `KEY_EXPIRED` / `TENANT_DISABLED`。

### 4.2 配置回源

`GET /internal/v1/config/current` → `GatewaySnapshot` JSON。

### 4.3 消费服务

需要 `X-Internal-Token`：

- `POST /internal/v1/events/usage`（UsageEvent JSON）→ 202 `{"accepted":true,"event_id":"..."}`
- `POST /internal/v1/events/audit`（AuditEvent JSON）→ 202

需要 `X-Admin-Token`：

- `GET /analytics/v1/usage/summary?tenant_id=&from=&to=`
- `GET /analytics/v1/usage/recent?tenant_id=&limit=50`
- `GET /analytics/v1/audit/recent?tenant_id=&limit=50`

## 5. 事件结构

### 5.1 UsageEvent

```json
{
  "event_id": "uuid",
  "occurred_at": "2026-12-22T04:00:00Z",
  "tenant_id": "t-10001",
  "key_id": "1",
  "agent_id": "support-bot",
  "model": "gpt-4o-mini",
  "route": "agent:support-bot:1",
  "method": "POST",
  "path": "/v1/agent/run",
  "status": 200,
  "stream": false,
  "input_tokens": 6,
  "output_tokens": 36,
  "total_tokens": 42,
  "tool_calls": 1,
  "ttft_ms": null,
  "duration_ms": 412,
  "trace_id": "trace-demo-1",
  "error_code": null,
  "degraded": false,
  "hitl": false
}
```

### 5.2 AuditEvent

```json
{
  "event_id": "uuid",
  "occurred_at": "2026-12-22T04:00:00Z",
  "tenant_id": "t-10001",
  "actor": "agent:ops-bot",
  "action": "TOOL_CALL",
  "resource_type": "tool",
  "resource_id": "delete_account",
  "detail": "{\"agent_id\":\"ops-bot\",\"risk_level\":\"CRITICAL\",\"hitl\":false,\"status\":200}",
  "trace_id": "trace-demo-1",
  "severity": "CRITICAL"
}
```

工具审计：`action=TOOL_HITL` 时表示转人工队列；`actor` 为 `agent:<agent_id>`。

## 6. 请求头改写与信任边界

向上游注入/覆盖：

```text
X-Tenant-Id, X-Agent-Id, X-Model-Name, X-Trace-Id, X-Request-Id, traceparent
```

- 客户端 `Authorization` / `X-Access-Key` 不会转发给上游；
- 仅当 `gateway.demo.allow-mock-headers=true` 时才透传 `X-Mock-*`（仅用于本地故障注入）；
- `X-Forwarded-Proto` / `X-Forwarded-For` 仅在 `gateway.security.trust-forwarded-headers=true` 时被信任；
- `X-Trace-Id` 会作为响应头回显；若未提供则生成；`traceparent` 始终是合法的 W3C 格式。
