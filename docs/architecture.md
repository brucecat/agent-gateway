# 架构与设计说明

## 1. 定位

Agent Gateway 面向多租户 Agent 应用，统一接入 Agent 编排、工具调用和 LLM 代理。和普通 Web 网关相比，它需要处理：

- 流式 SSE / WebSocket 的长连接生命周期；
- Agent 内部工具调用的二次鉴权；
- Token 预占、结算、补偿；
- 租户配额、模型灰度、租户/下游/模型粒度熔断；
- 调用链 traceId 与高基数业务维度指标；
- 控制面不可用时数据面继续服务。

## 2. 部署拓扑

```mermaid
flowchart LR
    C[客户端] --> A[APISIX 3.13 边缘]
    A --> D[gateway-data-plane]
    D --> R[(Redis)]
    D --> U[Agent / Tool / LLM]
    D --> K[(Kafka)]
    D -. 失败落盘 .-> S[本地 spool]
    P[gateway-control-plane] --> M[(MySQL)]
    P --> R
    P -->|版本化快照 + Admin API| A
    D -->|鉴权回源 / 快照回源| P
    K --> E[gateway-metrics-consumer]
    E --> CH[(ClickHouse)]
    E --> PR[Prometheus]
    D --> PR
    P --> PR
    PR --> G[Grafana]
```

### 2.1 选型结论

| 层 | 本仓库 | 原设计 | 说明 |
| --- | --- | --- | --- |
| 边缘 | APISIX 3.13 | APISIX | 通过 Admin API 动态同步 upstream 和 `/v1/*` route；TLS/SSE/WS 由 APISIX 处理 |
| Agent 策略数据面 | Spring WebFlux（Reactor Netty） | APISIX 插件 | 承载 Agent 专有语义：Key scope、工具授权、Token 预占/结算、TTFT、WS 会话、租户熔断；属于设计对比表中的 Java 自研路线 |
| 控制面 | Spring Boot MVC | 自研 | 租户、密钥、配额模板、策略、路由、审计、版本快照 |
| 存储 | MySQL 8.4 / Redis 7 | MySQL / Redis | 快照与租户元数据在 MySQL；限流、配额、鉴权缓存、熔断状态在 Redis |
| 消息 | Kafka | Kafka | usage / audit topic；数据面异步发送，失败本地 spool |
| 分析 | ClickHouse / H2 fallback | ClickHouse | ClickHouse 明细 + H2 本地模式；Prometheus 只做聚合指标 |

没有把所有逻辑做进 APISIX Lua 插件，是因为：

1. 需要完整交付并验证 Token 计费、工具 grant、租户级熔断、WS 会话、spool 等 Agent 语义；
2. 当前环境没有可二次开发的 APISIX 插件源码工程；
3. 数据面保持无状态、可水平扩展，控制面只负责发布版本化决策数据；
4. APISIX 仍是实际入口：控制面每次发布都会同步 edge route 和 upstream，实测请求/SSE/WS 均能经 APISIX 到达策略数据面。

数据面选型不是不可逆的：快照协议、Redis key 设计和 `X-Tenant-Id`/`X-Access-Key` 接口契约与 APISIX 解耦。若要把策略下沉到 APISIX，替换边缘即可。

## 3. 控制面

### 3.1 MySQL 模型

Flyway 迁移：[V1__init.sql](../gateway-control-plane/src/main/resources/db/migration/V1__init.sql) 是结构唯一真源。

| 表 | 用途 |
| --- | --- |
| `quota_template` | free / pro / enterprise 等配额模板 |
| `tenant` | 租户及状态、套餐、联系人 |
| `gateway_policy` | 全局策略或租户策略覆盖（JSON 文本） |
| `tenant_permission` | 租户允许的 AGENT/TOOL/MODEL |
| `api_key` | Key 摘要、前缀、状态、过期时间、IP 白名单 |
| `api_key_scope` | Key 限定可访问资源；空集合 = 不额外限制 |
| `agent_route` | 租户专属或全局 Agent 上游、stream/fallback/WS URL、权重 |
| `model_route` | 模型上游、权重、fallback_model |
| `tool_route` | 工具上游、风险等级、启用状态 |
| `agent_tool_grant` | Agent 粒度工具授权；租户专属 grant 与全局 grant 取并集 |
| `audit_log` | 控制面管理操作审计 |
| `config_state` | 单调递增快照版本（单行锁） |
| `config_snapshot` | 不可变快照 JSON、SHA-256 checksum、发布时间 |
| `flyway_schema_history` | Flyway 自身 |

### 3.2 策略解析顺序

1. 全局策略（`PolicyConfig` 默认值/全局行）；
2. 配额模板覆盖 QPS、每日请求、每日 Token、并发流上限；
3. 租户策略覆盖剩余字段；`global_qps_limit`、`connect_timeout_ms`、`fail_open_on_store_error` 只允许全局设置；
4. 构建快照时做 `PolicyConfig.validate()`，任何非法值都拒绝写入。

### 3.3 快照发布

- `SnapshotService.publish()` 使用 `config_state` 悲观锁，`version = version + 1`；
- 从 MySQL 读取全局策略、模板、租户、权限、路由、grant，解析每租户有效策略；
- 生成 `GatewaySnapshot` JSON，保存到 `config_snapshot`（checksum 为 SHA-256）；
- 提交后写 Redis：
  - `gateway:config:current`
  - `gateway:config:version`
  - `gateway:config:current:v{version}`（1h TTL）
  - 发布 `gateway:config:changed`
- 如启用 APISIX，则通过 Admin API PUT upstream/route；失败只记录，不回滚 MySQL 快照，下一次发布或数据面直连仍可工作；
- 数据面每 2 秒从 Redis 拉取最新版本；Redis 不可用时回源 `GET /internal/v1/config/current`；两者都不可用时使用内存/本地文件的上次成功快照。

快照只包含启用路由；数据面在加载新版本时清空本地鉴权兜底缓存，并发布 `SnapshotUpdatedEvent`。

### 3.4 密钥生命周期

- 生成 `ak_` + 32 位随机 Base62、`sk_` + 48 位随机 Base62；
- 数据库只存 SHA-256(accessKey) 与 SHA-256(secretKey)，明文只返回一次；
- Key 状态：ACTIVE / DISABLED / REVOKED；过期时间独立检查；
- 轮换：
  - 新 Key 自动继承旧 Key 的 scope/IP/过期时间；
  - `grace_seconds=0` 时旧 Key 立即 disabled；
  - `grace_seconds>0` 时旧 Key 保持 active 直到 min(旧过期, now+grace)；
- 禁用/撤销/轮换会删除 `auth:key:{sha256}` 缓存并发布新快照，数据面下一轮刷新清空本地缓存。

## 4. 数据面

### 4.1 请求生命周期（Agent 非流式）

```text
HTTP
 -> GatewayWebFilter：trace/HTTPS/大小/安全响应头
 -> AuthService：X-Tenant-Id + X-Access-Key -> Redis auth cache -> 控制面 introspect -> 本地兜底
 -> PermissionService：租户 Agent/Model 权限 + Key scope
 -> RouteResolver：租户专属优先 + 权重排序 + fallback targets
 -> QuotaService.admit：tenant QPS -> global QPS -> 并发流 -> 日请求 -> Token 预占
 -> CircuitBreakerService：tenant breaker
 -> ProxyExecutor：逐个 target 检查 route breaker；5xx/429/超时切下一个
 -> 上游响应：解析 usage/tool_calls；estimate fallback
 -> UsageService：指标 + Kafka 事件 + Token 结算 + tenant breaker 结果
```

任何准入失败返回统一错误体；已取得的日请求/Token/连接配额按相反顺序释放。QPS 消耗不回滚。

### 4.2 鉴权缓存

Redis key：`auth:key:{sha256(accessKey)}`，值是 `AuthIntrospection` JSON。TTL 取 `auth.cache-ttl-seconds` 与 Key 剩余过期时间的较小值；失败 Key 不缓存。

查找顺序：

1. Redis（启用时）；
2. 控制面 `POST /internal/v1/auth/introspect`（成功后回填 Redis + Caffeine 本地缓存）；
3. 控制面不可用时，使用仍未过期的本地缓存；
4. 再失败返回 503 `AUTH_SERVICE_UNAVAILABLE`。

数据面在每次新快照到达时清空本地缓存；Redis 缓存由控制面在 Key 状态改变时主动失效。

### 4.3 限流/配额存储

Redis key 命名（租户 ID 作为 hash tag，便于 Redis Cluster）：

| Key | 类型 | 说明 |
| --- | --- | --- |
| `tenant:{tid}:qps:window` | Hash | 租户令牌桶：tokens / ts |
| `gateway:qps:global` | Hash | 全局限流令牌桶 |
| `tenant:{tid}:req:daily:{yyyyMMdd}` | String | 自然日请求计数 |
| `tenant:{tid}:token:daily:{yyyyMMdd}` | Hash | `used` + `reserved` + 每个请求的 `r:{requestId}`（TTL 2 天） |
| `tenant:{tid}:sse:conn` | ZSet | 并发 SSE/WS 连接，score 为获取时间 |
| `cb:{name}:state` | Hash | `state` / `open_until` / `probes` / `probes_ok` / `fail_streak` |
| `cb:{name}:ok` / `cb:{name}:fail` | ZSet | 滑窗成功/失败事件，score 为 Redis 服务器毫秒时间 |

Lua 在 `gateway-data-plane/src/main/resources/lua/`：

- `qps_bucket.lua`：按 Redis TIME 做令牌桶；
- `daily_counter.lua` / `daily_decrement.lua`：日计数与回滚；
- `connection_acquire.lua` / `connection_release.lua`：并发流槽位与过期清理；
- `token_reserve.lua` / `token_settle.lua` / `token_release.lua`：预占-结算-释放；
- `read_usage.lua`：一次读取请求/Token/连接用量；
- `circuit_before.lua` / `circuit_record.lua`：三态熔断与滑窗。

每个脚本都是原子操作，数据面一次维度一次往返。Redis 异常时 `ResilientQuotaStore` / `ResilientCircuitBreakerStore` 切到单实例内存实现，并记录 `agent_gateway_store_fallbacks_total`。`fail_open_on_store_error=false` 时日请求/Token 相关错误返回 503，而不是宽松放行。

### 4.4 Token 语义

- 估算输入：Agent 用 `input` / `messages`；LLM 用 `messages`；中文按 CJK 码点约 1.5 token，其他非空白字符约 0.25 token，并加消息开销；
- 预占量：`max(1, estimate) + min(max_tokens 或策略上限, token_reservation_max_output)`；
- 上游返回 usage（支持 `prompt_tokens`/`completion_tokens`、`input_tokens`/`output_tokens`、camelCase）时，以真实值结算；
- 没有 usage 时按回答内容估算；SSE 结束仍未出现 usage 则用累计 delta 文本估算；
- 失败/超时/流中断/观测到上游 `event: error` 时释放预占（不记已用 Token）；成功才 `settle`；
- 日 Token 上限允许实际用量略超预占（因为预占是估算），之后请求会被拒绝；日请求计数在失败时回滚。
- Kafka 事件发布是异步订阅；Token/日请求/连接释放和熔断结果也以独立订阅执行，不随 HTTP 响应或 SSE/WS 关闭而取消（客户端常见行为是在收到 `[DONE]` 后立即断开）。

### 4.5 熔断状态机

```text
CLOSED -- 滑窗错误率超阈值 或 连续失败数达标 --> OPEN
OPEN   -- open_until 到期，且半开探测槽未满 --> HALF_OPEN（放行探测）
HALF_OPEN -- 探测成功数达标 --> CLOSED
HALF_OPEN -- 任一探测失败 --> OPEN
```

默认策略：10s 窗口，至少 20 次请求且错误率 > 30%，或连续 20 次失败，打开 30s，半开 2 个探测。租户/路由都可以在 `PolicyConfig` 覆盖。

租户熔断在租户维度汇总最终失败；Agent/Model/Tool 路由熔断在目标维度记录。一个租户的 breaker key 带租户 ID，不会影响其他租户。

### 4.6 SSE 与 WebSocket

- SSE：
  - 上游 2xx 后才向客户端提交 `text/event-stream` 头；
  - `Accept: text/event-stream`，不附加会缓冲响应的压缩；
  - 连接/首包/整体超时分别配置；首包超时产生 `event: error`；
  - 旁路解析每个 `data:` 帧的 usage/error，不修改原始字节；
  - 结束时结算 Token、释放并发槽；中断时释放预占。
- WebSocket：
  - `GET /v1/agent/ws?agent_id=...`，握手头携带 `X-Tenant-Id` + `X-Access-Key`；
  - 连接建立后校验权限、路由、配额、租户熔断，连接到上游 `ws_url`；握手失败按权重尝试下一个目标；
  - 客户端和上游双向转发文本/二进制帧，只旁路解析文本 usage；
  - 整体 `request_timeout_ms` 约束会话时长；断开/报错时记录熔断结果并释放配额；
  - 鉴权错误在升级后以 CloseStatus 1008/1002 关闭；HTTP 接口才返回 401 JSON。

### 4.7 降级顺序

- Agent 主路由失败/熔断 → `fallback_url` / `fallback_stream_url` / `fallback_ws_url`；
- 如果 fallback 已输出内容，不会再回退到其他目标；
- Model 主模型组不可用 → 配置的 `fallback_model` 组（需租户和 Key 允许）；
- 全部不可用 → 503，消息体带错误码和 `Retry-After`；
- 高风险工具：`hitl_enabled` + 风险等级 >= `hitl_risk_threshold` → 转发 HITL 队列，HTTP 202。

## 5. 异步链路与可观测

```text
data plane --Kafka--> usage / audit --consumer--> ClickHouse (FINAL)
                                      \-> H2 (local fallback)
                                      \-> Prometheus counters
```

- 数据面事件发送是订阅式异步，不阻塞主响应；Kafka 发送/HTTP ingest 失败写 `data/spool/*.json`，调度器按序重放；
- 消费端以 Kafka offset 为事实来源，ClickHouse 插入失败时由 `DefaultErrorHandler` 无限退避重试，保留消息；
- ClickHouse 表使用 `ReplacingMergeTree(occurred_at)` + `FINAL`，重复 eventId 读时去重；
- 所有时间戳以 UTC 序列化，ClickHouse 客户端固定 `session_timezone=UTC` 并使用 `yyyy-MM-dd HH:mm:ss.SSS` 写入 DateTime64(3)；
- 事件字段与 topic 见 [operations.md](operations.md) 与共享类 `UsageEvent` / `AuditEvent`。

## 6. 故障与降级矩阵

| 故障 | 数据面行为 | 代价/备注 |
| --- | --- | --- |
| Redis 不可用 | 限流/配额/熔断切本地内存；鉴权回源控制面或本地缓存；快照回源控制面 | 各实例配额独立，可能短暂超限；`fail_open_on_store_error=false` 时直接 503 |
| 控制面不可用 | 使用最后快照、Redis auth cache/本地缓存继续服务 | 新 Key 无法在线校验；缓存过期前已鉴权流量继续 |
| Kafka 不可用 | 响应不受影响；事件落本地 spool，恢复后按序重发 | 需持久化磁盘；spool 有上限 |
| ClickHouse 不可用 | 消费端重试、offset 不前进 | 消息积压，ClickHouse 恢复后追平 |
| 某模型/Agent 目标 5xx | 权重切换到其他目标，必要时 fallback；熔断后直接跳过 | 已输出的 SSE 不会重放 |
| 租户错误率超标 | 仅该租户熔断/半开探测 | 其他租户不受影响 |

## 7. 设计条目对照

| 原设计 | 实现 |
| --- | --- |
| APISIX 数据面 | APISIX 边缘 + 动态 Admin API 同步；策略数据面为 WebFlux |
| 租户模型、配额模板、策略覆盖 | `tenant` / `quota_template` / `gateway_policy` + `PolicyConfig` |
| Key 多密钥、启停、过期、scope、IP 白名单 | `api_key` / `api_key_scope` + `AuthService` / `IpMatcher` |
| 全局限流、租户 QPS、并发 SSE、日请求、Token 预占 | Redis Lua + `QuotaService` |
| 租户/下游/模型熔断、半开探测、降级 | Redis Lua 熔断 + `ProxyExecutor` / `StreamingProxyExecutor` |
| 超时分层 | `connect_timeout_ms` / `first_token_timeout_ms` / `request_timeout_ms` |
| tenant+agent、模型权重、工具路由 | `RouteResolver` + 三张路由表 |
| SSE/WebSocket 透传 | `AgentService` / `LlmService` / `AgentWebSocketHandler` |
| traceId、tenantId、otel 上下文透传 | `GatewayWebFilter` + `TraceSupport` + `UpstreamHeaderFactory` |
| 指标标签、Kafka、ClickHouse、Prometheus | `GatewayMetrics`、`SpoolingEventPublisher`、`gateway-metrics-consumer` |
| 高风险工具审计、HITL | Tool audit event + `/hitl/review` 转发 |
| Redis/Kafka/控制面故障预案 | `ResilientQuotaStore`、spool replay、本地快照/缓存、容器编排 |

## 8. 未覆盖的生产项

这些边界在 [README](../README.md) 和 [verification.md](verification.md) 中如实列出：JWT/JWKS、MySQL 账单主记录、MySQL 分库分表、Redis Cluster 实际部署、Kafka 多副本、多可用区、OTLP span collector、自动密钥轮转定时任务以及容量 SLA/压测数字。
