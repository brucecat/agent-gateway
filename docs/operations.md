# 运维与配置

## 1. 进程与 profile

| 服务 | 默认 profile | 端口 | 关键依赖 |
| --- | --- | --- | --- |
| gateway-control-plane | `local` | 8081 | H2（local）/ MySQL（prod）；可选 Redis、APISIX |
| gateway-data-plane | `local` | 8080 | 控制面；Redis/Kafka 可选（prod 默认启用） |
| gateway-metrics-consumer | `local` | 8082 | H2（local）/ ClickHouse（prod）；Kafka 可选 |
| gateway-mock-upstreams | 无 | 8089 | 无 |

`local` 目标是不起任何外部中间件也能跑：控制面 H2 并自动 seed，数据面不连 Redis、事件走 HTTP，消费端 H2 且 Kafka 关闭。`prod` 指向真实中间件；生产必须显式设置所有 token 和密码。

## 2. Compose 环境变量

Compose 默认值都可以用 `.env` 覆盖，完整示例见根目录 `.env.example`。

| 变量 | 默认 | 用途 |
| --- | --- | --- |
| `MYSQL_DATABASE` / `MYSQL_USER` / `MYSQL_PASSWORD` | `agent_gateway` / `agent_gateway` / `agent_gateway` | 控制面数据库 |
| `MYSQL_ROOT_PASSWORD` | `root` | 仅 MySQL 容器初始化/健康检查 |
| `GATEWAY_ADMIN_TOKEN` | `dev-admin-token` | `/admin/**` 鉴权 |
| `GATEWAY_INTERNAL_TOKEN` | `dev-internal-token` | 服务间鉴权、消费端 ingest |
| `GATEWAY_DEMO_SEED` | `true` | 是否写入演示租户/密钥/路由 |
| `GATEWAY_REQUIRE_HTTPS` | `false` | 数据面是否拒绝非 HTTPS 请求 |
| `GATEWAY_TRUST_FORWARDED_HEADERS` | `false` | 是否信任 `X-Forwarded-Proto` |
| `GATEWAY_ALLOW_MOCK_HEADERS` | `true` | 是否透传 `X-Mock-*` 故障注入头；生产设 false |
| `CLICKHOUSE_DATABASE` / `CLICKHOUSE_USER` / `CLICKHOUSE_PASSWORD` | `agent_gateway` / `default` / `clickhouse` | ClickHouse 及消费端 |
| 各 `*_PORT` | 见 `.env.example` | 宿主机端口映射 |

控制面：

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | MySQL localhost | `prod` 数据源 |
| `DB_POOL_SIZE` | 20 | Hikari 最大连接数 |
| `GATEWAY_REDIS_ENABLED` | prod `true` | 发布快照/缓存是否启用 |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | localhost/6379/空 | Redis |
| `GATEWAY_APISIX_ENABLED` | false | 是否同步 APISIX 边缘 |
| `GATEWAY_APISIX_ADMIN_URL` | `http://localhost:9180` | APISIX Admin 地址 |
| `GATEWAY_APISIX_ADMIN_KEY` | 空 | APISIX Admin key |
| `GATEWAY_APISIX_DATA_PLANE_NODES` | `127.0.0.1:8080` | 上游节点，多个用逗号分隔 |
| `GATEWAY_DEMO_UPSTREAM_BASE_URL` | `http://localhost:8089` | seed 路由的上游基址 |

数据面：

| 变量 | 默认（local / prod） | 说明 |
| --- | --- | --- |
| `CONTROL_PLANE_URL` | `http://localhost:8081` | 鉴权/配置回源 |
| `GATEWAY_REDIS_ENABLED` | false / true | 是否使用 Redis |
| `GATEWAY_EVENTS_MODE` | http / kafka | 事件投递 |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `GATEWAY_CONFIG_CACHE_FILE` | `./data/config-cache.json` | 最后成功快照 |
| `GATEWAY_CONFIG_REFRESH_MS` | 2000 | 快照轮询周期 |
| `GATEWAY_SPOOL_DIR` | `./data/spool` | 事件 spool 目录 |
| `GATEWAY_SPOOL_MAX_FILES` | 5000 | spool 上限，超限删最旧 |
| `GATEWAY_SPOOL_RETRY_MS` | 5000 | 重放周期 |
| `GATEWAY_ALLOW_MOCK_HEADERS` | false（local 由 profile 设 true，可用环境变量覆盖） | 演示故障注入头 |
| `GATEWAY_REQUIRE_HTTPS` | false / true | 强制 HTTPS |
| `GATEWAY_TRUST_FORWARDED_HEADERS` | false / true | 信任代理头 |
| `GATEWAY_QUOTA_ZONE` | `Asia/Shanghai` | 配额自然日 |
| `GATEWAY_HITL_URL` | Mock HITL | 人工审核地址 |
| `GATEWAY_AUTH_CACHE_TTL_SECONDS` | 300 | Redis auth 缓存 TTL |
| `GATEWAY_AUTH_LOCAL_CACHE_TTL_SECONDS` | 60 | 本地兜底 TTL |
| `GATEWAY_MAX_REQUEST_BYTES` | 1048576 | 请求体/解码最大字节 |

消费端：

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `GATEWAY_STORAGE_MODE` | local `h2` / prod `clickhouse` | `h2` 或 `clickhouse` |
| `GATEWAY_KAFKA_ENABLED` | false / true | 是否消费 Kafka |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `CLICKHOUSE_URL` / `CLICKHOUSE_DATABASE` / `CLICKHOUSE_USER` / `CLICKHOUSE_PASSWORD` | 见上 | ClickHouse HTTP 接口 |
| `GATEWAY_KAFKA_GROUP_ID` | `agent-gateway-metrics-consumer` | 消费组 |
| `GATEWAY_KAFKA_CONCURRENCY` | 1 | 并发消费者 |

## 3. 配置发布与 APISIX

1. 控制面启动时 `BootstrapService` 建全局策略、模板（free/pro/enterprise）、demo 数据，并发布快照；
2. 之后任何管理写操作（租户、权限、Key、策略、路由）成功后都会主动发布；
3. 发布同时：
   - 写 MySQL 版本化快照；
   - 写 Redis 并发布变更事件；
   - 若启用了 APISIX，则 PUT upstream/route；
4. APISIX 当前只管理：
   - upstream：`agent-gateway-data-plane`，节点来自 `GATEWAY_APISIX_DATA_PLANE_NODES`；
   - route：`agent-gateway-v1`，URI `/v1/*`，`enable_websocket=true`；
5. 如果 APISIX 暂时不可用，MySQL 快照仍提交；数据面直连仍可用。但在下一次成功发布前，APISIX 边缘可能保留旧 upstream 配置（只影响边缘入口）。

`deploy/apisix/config.yaml` 中的 Admin key 是公开演示值 `edge-admin-key`，生产必须修改并同步修改 Compose 环境变量。

## 4. 数据存储

### 4.1 MySQL

- 迁移：`gateway-control-plane/src/main/resources/db/migration/V1__init.sql`，由 Flyway 在控制面启动时自动执行；
- 字符集/排序需使用 MySQL 8.4 默认 utf8mb4；
- 数据面不直连 MySQL；
- 多实例控制面共享 `config_state` 行锁，可避免快照版本竞争；MySQL 主从/高可用由部署层提供。

### 4.2 Redis key

| Key 模式 | 类型 | 写入方 | 默认 TTL/说明 |
| --- | --- | --- | --- |
| `gateway:config:current` | String | 控制面 | 永久，快照 JSON |
| `gateway:config:version` | String | 控制面 | 永久 |
| `gateway:config:current:v{n}` | String | 控制面 | 1 小时 |
| `gateway:config:changed` | Pub/Sub | 控制面 | 变更通知 |
| `auth:key:{sha256}` | String | 数据面 | 300s，受 Key 过期时间约束 |
| `tenant:{tid}:qps:window` | Hash | 数据面 | 令牌桶，较短 TTL |
| `gateway:qps:global` | Hash | 数据面 | 全局令牌桶 |
| `tenant:{tid}:req:daily:{yyyyMMdd}` | String | 数据面 | 2 天 |
| `tenant:{tid}:token:daily:{yyyyMMdd}` | Hash | 数据面 | 2 天，请求级 `r:{requestId}` |
| `tenant:{tid}:sse:conn` | ZSet | 数据面 | 连接槽，带过期清理 |
| `cb:{scope}:state` / `:ok` / `:fail` | Hash/ZSet | 数据面 | 熔断器滑窗 |

`tenant:{tid}:*` 的 hash tag 保证同租户脚本操作落在同一 slot，可迁移到 Redis Cluster（集群模式需另配 cluster 拓扑；当前 Compose 是单节点）。

### 4.3 Kafka

- topic：`agent-gateway-usage`、`agent-gateway-audit`；
- 生产建议每个 topic 至少 3 副本，使用独立 topic 的消费组；
- 事件 key 为 tenant_id，便于按租户分区（数据面 Kafka producer 以 tenant 为 key）；
- 消费端 `enable-auto-commit=false`，记录级 ack；`CommonErrorHandler` 在存储故障时无限退避，非重试异常（JSON/非法参数）跳过；
- 消费幂等：H2 主键；ClickHouse 以 eventId + `FINAL` 去重。

### 4.4 ClickHouse

DDL：[init.sql](../gateway-metrics-consumer/src/main/resources/clickhouse/init.sql)。两张表：

- `usage_events`：请求级用量、Token、延迟、TTFT、tool_calls、trace、degraded、hitl；
- `audit_events`：操作/工具审计与严重级别。

Compose 通过 `/docker-entrypoint-initdb.d/init.sql` 自动执行。其他环境需手动：

```bash
curl -sS 'http://localhost:8123/' -u default:clickhouse --data-binary @gateway-metrics-consumer/src/main/resources/clickhouse/init.sql
```

2026-12-22 发现并修复了一个真实兼容性问题：默认 JSONEachRow 解析不接受带小数的 Unix epoch 时间；现在写入 `yyyy-MM-dd HH:mm:ss.SSS` UTC 字符串，并在 HTTP 查询参数中固定 `session_timezone=UTC`。

### 4.5 账单/日汇总

MySQL 当前保存控制面元数据，不维护账单汇总表；用量明细在 ClickHouse。可按需在结算任务中执行类似：

```sql
SELECT toDate(occurred_at) AS day,
       tenant_id,
       count() AS requests,
       sum(input_tokens) AS input_tokens,
       sum(output_tokens) AS output_tokens,
       sum(total_tokens) AS total_tokens
FROM agent_gateway.usage_events FINAL
WHERE occurred_at >= today() - 7
GROUP BY day, tenant_id
ORDER BY day, tenant_id;
```

## 5. 故障处理

### Redis 不可用

- 默认：数据面降级到实例内存（由全局策略 `fail_open_on_store_error` 控制），记录 `agent_gateway_store_fallbacks_total{store="..."}`；
- 鉴权依次尝试 Redis、控制面、本地缓存；快照依次尝试 Redis、控制面、本地文件；
- 风险：多实例下每日配额/熔断状态不共享，可能超限或漏熔断；
- 如业务不能容忍，设置全局策略 `fail_open_on_store_error=false`，配额存储错误直接 503；熔断器仍使用本地状态以便保护上游；
- 恢复后，Redis 会由控制面重新发布快照和 auth cache 回填。

### Kafka 不可用

- 数据面事件发送失败进入 `GATEWAY_SPOOL_DIR`，不影响响应；
- 查看 spool：`ls ./data/spool`；恢复后调度器按文件顺序发送并删除成功文件；
- 消费端故障时查看 consumer group lag：
  `kafka-consumer-groups --bootstrap-server ... --describe --group agent-gateway-metrics-consumer`；
- 不要手动清空 spool；如确认消息不再需要，应先停数据面并归档。

### 控制面不可用

- 已缓存 Key、已加载快照继续服务；
- 新 Key/新租户/新策略无法生效，缓存过期后新流量可能 401/503；
- 控制面恢复后会自动发布快照，数据面 2 秒内刷新。

### ClickHouse 不可用

- 消费端记录重试日志，offset 不前进，lag 上升；
- ClickHouse 恢复后自动继续消费并追平；不要重启全部消费实例来“修复”，避免重平衡风暴；
- 若 ClickHouse 长期不可用而 Kafka retention 到期，数据会丢失；按 SLO 设置 retention 与告警。

### APISIX 不可用

- 客户端可临时直连数据面（8080），核心功能不依赖 APISIX；
- APISIX/etcd 恢复后，控制面下一次发布（或手动 `POST /admin/v1/config/publish`）刷新边缘；
- APISIX Admin key 与 Compose 中的环境变量需一致。

### 熔断打开

```bash
# 查看某租户熔断状态
redis-cli -p 6379 HGETALL 'cb:{t:t-10001:tenant}:state'
```

修复上游后，可等待 `circuit_open_seconds` 到期进入半开；不要通过删除状态键绕过熔断，除非已确认上游恢复且有监控。

## 6. 密钥与安全

- 所有默认值（`dev-admin-token`、`dev-internal-token`、`edge-admin-key`、数据库/ClickHouse 密码、演示 Access Key）只能用于 demo；
- API Key 明文仅创建/轮换响应返回一次；数据库只保存 SHA-256；
- 生产：
  - 通过密钥管理系统注入环境变量，不要把 `.env` 提交；
  - 设置 `GATEWAY_REQUIRE_HTTPS=true`、`GATEWAY_TRUST_FORWARDED_HEADERS=true`，在 APISIX/负载均衡终止 TLS；
  - 关闭 `GATEWAY_ALLOW_MOCK_HEADERS`、`GATEWAY_DEMO_SEED`；
  - 限制 APISIX Admin/MySQL/Redis 网络访问；
  - 为 Key 设置 IP 白名单与最小 scope；
  - 定期轮换 Key，使用 grace 窗口避免瞬间断流；
  - 控制面 `X-Admin-Actor` 可记录操作人，建议接入 IAM。
- 本仓库没有 JWT/JWKS 登录；JWT 认证可在 API Key 校验层之前接入。

## 7. 容量与扩展

- 数据面无状态：持续刷新快照，可直接增加实例并置于 APISIX/负载均衡后；
- Redis 状态共享是跨实例精确配额/熔断的前提；Redis Cluster 时租户 hash tag 已就绪；
- Kafka 分区数与消费组并行度匹配；消费端已开启无限重试以防丢事件，需要监控 lag；
- ClickHouse 适合明细查询；超大数据量可按天分区（当前 DDL 未分区，作为扩展）；
- Prometheus 抓取数据面与控制面 `/actuator/prometheus`；Grafana dashboard 见 `deploy/grafana/dashboards/agent-gateway.json`；
- 未提供容量/SLA 实测数据；上线前应做 Redis/MySQL/上游压力测试并按目标 QPS 调整连接池、Netty 线程与超时。

## 8. 可观测

Prometheus jobs 配置见 `deploy/prometheus/prometheus.yml`，默认抓取：

- control-plane:8081 `/actuator/prometheus`
- data-plane:8080 `/actuator/prometheus`
- metrics-consumer:8082 `/actuator/prometheus`

常用指标前缀：

- `agent_gateway_requests_total`、`agent_gateway_request_duration_seconds`、`agent_gateway_ttft_seconds`
- `agent_gateway_tokens_total`、`agent_gateway_rate_limited_total`、`agent_gateway_quota_exhausted_total`
- `agent_gateway_circuit_open_total`、`agent_gateway_upstream_failures_total`
- `agent_gateway_sse_connections_active`、`agent_gateway_config_version`
- `agent_gateway_store_fallbacks_total`、`agent_gateway_spool_size`
- `agent_gateway_consumer_usage_events_total` / `agent_gateway_consumer_audit_events_total` / store failures

Grafana 默认数据源 provisioning 指向 Compose 内 Prometheus；默认账号密码由 `.env` 控制。

## 9. OpenTelemetry/账单/多活

- 当前实现了 `traceparent`/`X-Trace-Id`/traceId 传播；如需要 OTel span，可在镜像中挂载 OpenTelemetry Java agent，配置 OTLP endpoint，并设置 `OTEL_SERVICE_NAME`。当前 Compose 未启用 collector，因此该能力未做端到端验收；
- MySQL 账单汇总表未建；ClickHouse SQL 可作为结算任务的输入；
- 多可用区/主从/Redis Cluster/Kafka 多副本未在 Compose 体现，生产部署需在基础设施层实现。
