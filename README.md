# Agent Gateway

多租户 Agent 平台 API 网关：用一套统一入口承载 Agent 编排、工具调用和 LLM 调用，并处理长流式 SSE / WebSocket、Token 配额、租户限流、熔断降级、模型灰度、异步用量与审计。

技术栈：Java 21、Spring Boot 3.5、Spring WebFlux、MySQL 8.4、Redis 7、Kafka、ClickHouse、Prometheus + Grafana、APISIX 3.13 边缘、OpenTelemetry trace context（W3C `traceparent`）。

> 本仓库给出的不是“只写了一个转发过滤器”的 demo：控制面、数据面、指标消费、Mock 上游、真实依赖编排、自动化测试和压测入口都在同一套可运行工程里。

## 架构

```mermaid
flowchart LR
    Client[Web / SDK / 业务服务] --> APISIX[APISIX 边缘<br/>TLS / 路由 / SSE / WS]
    APISIX --> DataPlane[Agent 策略数据面<br/>Spring WebFlux 集群]

    ControlPlane[自研控制面<br/>租户 / 密钥 / 策略 / 路由] --> MySQL[(MySQL 8.4)]
    ControlPlane -->|版本化快照 + Admin API| APISIX
    ControlPlane -->|快照 / 密钥缓存| Redis[(Redis 7)]
    ControlPlane -->|鉴权缓存失效| Redis

    DataPlane -->|鉴权 / 限流 / 配额 / 熔断| Redis
    DataPlane -->|运行时快照 / 密钥回源| ControlPlane
    DataPlane -->|Agent / Tool / LLM| Upstreams[Agent 编排 / Tool / LLM 代理]
    DataPlane -->|异步用量 / 审计| Kafka[(Kafka)]
    DataPlane -. 投递失败先落盘再重放 .-> Spool[本地 spool]

    Kafka --> Consumer[指标消费服务]
    Consumer --> ClickHouse[(ClickHouse)]
    Consumer --> Prometheus[Prometheus]
    Prometheus --> Grafana[Grafana]
    DataPlane --> Prometheus
    ControlPlane --> Prometheus
```

### 组件与职责

| 组件 | 职责 | 实测 |
| --- | --- | --- |
| `gateway-control-plane` | 租户、多密钥、配额模板、策略叠加、Agent/Model/Tool 路由、审计、版本化快照、APISIX Admin 同步 | MySQL 8.4 + Redis + 真实 APISIX 联调通过 |
| `gateway-data-plane` | API 密钥鉴权、作用域与工具授权、Redis Lua 限流/配额、Token 预占-结算-释放、租户/路由熔断、SSE/WebSocket 透传、TTFT、trace 传播、Kafka 异步事件与 spool | Redis Lua、APISIX 边缘、Kafka spool、故障降级均实跑 |
| `gateway-metrics-consumer` | Kafka / HTTP 双入口消费，ClickHouse 明细（H2 降级），用量汇总与审计查询，Prometheus 指标 | Kafka + ClickHouse 实际写入、存储故障时持锁重试通过 |
| `gateway-mock-upstreams` | Agent 编排、工具、OpenAI 兼容 LLM、HITL 队列的 Mock 与故障注入 | 23 个测试，含 SSE/WS 原始帧与故障场景 |
| `gateway-common` | 共享快照、策略、鉴权、用量/审计事件与错误模型 | 被所有模块使用 |

### 数据面选型说明

原方案优先推荐 APISIX 做数据面。本仓库仍然部署并动态配置 APISIX：

- 控制面每次发布快照都会通过 APISIX Admin API 更新 upstream（数据面集群）和 `/v1/*` 路由；
- APISIX 负责边缘接入、协议路由、SSE/WebSocket 转发，实测 `9080` 入口；
- Agent 语义策略（密钥作用域、按工具授权、Token 预占/修正、SSE 首个 Token 超时、WS 会话生命周期、租户级熔断）放在 WebFlux 数据面。

之所以没有把所有策略写进 APISIX Lua 插件，是因为本机环境没有可直接二次开发的 APISIX 插件工程，而本项目的验收重点是这些 Agent 专有语义的真实可运行性。设计文档的对比表本身也把 “Spring Cloud Gateway / 自研 Java 数据面” 列为方案；这里的策略数据面就是该路线。如果后续要把策略下沉到 APISIX，控制面发布的版本化快照、Redis 数据结构和外部 API 契约可以直接复用。

## 快速开始

### 方式一：Docker Compose 全栈（推荐）

前置条件：Docker Desktop / Docker Engine + Compose v2，至少 8 GB 可用内存。

```bash
cp .env.example .env
# 修改 .env 里的密码和令牌；端口冲突也改这里
docker compose up -d --build
docker compose ps
```

启动服务：MySQL 8.4、Redis 7、ZooKeeper、Kafka、ClickHouse、etcd、APISIX、Mock 上游、控制面、数据面、指标消费、Prometheus、Grafana。

默认入口：

- APISIX 边缘：`http://localhost:9080`（推荐客户端入口；SSE/WS 均可）
- 数据面直连：`http://localhost:8080`
- 控制面 Admin API：`http://localhost:8081/admin/v1`
- 指标查询：`http://localhost:8082/analytics/v1`
- Prometheus：`http://localhost:9090`
- Grafana：`http://localhost:3000`（默认 admin/admin，可在 `.env` 修改）
- APISIX Admin：`http://localhost:9180`（demo key `edge-admin-key`）

首次构建会编译全部 Maven 模块并拉取镜像，时间取决于网络。若端口已被占用，复制 `.env.example` 为 `.env` 后调整 `MYSQL_PORT` / `REDIS_PORT` / `GRAFANA_PORT` 等变量即可；服务间通信仍使用 Compose 网络内部端口。

验证：

```bash
curl -s http://localhost:8081/actuator/health
curl -s http://localhost:9080/v1/quota/info \
  -H 'X-Tenant-Id: t-10001' \
  -H 'X-Access-Key: ak_live_demo_10001_primary'
```

### 方式二：无外部依赖的本地 Mock 运行

默认 profile 是 `local`：控制面用 H2，数据面不使用 Redis，消费服务用 H2 且不启用 Kafka，数据面事件走 HTTP 发给消费服务，Mock 上游自带全部下游。适合只装了 JDK 和 Maven 的机器。

```bash
mvn -DskipTests package

# 分别打开四个终端（或后台运行）；建议按此顺序启动
java -jar gateway-mock-upstreams/target/gateway-mock-upstreams-1.0.0.jar
java -jar gateway-metrics-consumer/target/gateway-metrics-consumer-1.0.0.jar
java -jar gateway-control-plane/target/gateway-control-plane-1.0.0.jar
java -jar gateway-data-plane/target/gateway-data-plane-1.0.0.jar
```

启动后访问 `http://localhost:8080`（无 APISIX 边缘时直连数据面）。控制面启动时会建表、写入全局策略和演示路由/租户/密钥。

### 本地演示控制台

仓库带有一个不依赖 npm 包的本地操作台，直接调用真实后端，适合在浏览器里看网关的鉴权、配额、SSE、工具授权与异步用量链路。Node 20+ 即可：

```bash
node demo-ui/server.mjs

# 浏览器打开
http://127.0.0.1:4173
```

![本地演示控制台](docs/assets/local-console.png)

控制台通过同源代理连接本机 `8080`（数据面）、`8081`（控制面）和 `8082`（指标消费），因此不需要修改后端 CORS。支持：

- Agent JSON / SSE 流式请求、输入和模型切换；
- 故障注入（`agent-5xx`、`agent-timeout`、`stream-error`）；
- 工具调用，实时看到 200 / 403 / HITL 等结果；
- 配额透视、最近请求、最近审计；
- 4 个后端服务在线状态检查。

不依赖前端构建工具；若端口被占用，可用 `DEMO_UI_PORT=5173 node demo-ui/server.mjs`。更细的代理映射和环境变量见 [demo-ui/README.md](demo-ui/README.md)。

### 演示租户和密钥

`gateway.demo.seed=true` 时会写入以下公开演示数据，仅用于本地/演示；生产 profile 默认关闭 seed。

| 租户 | 套餐 | Access Key | 说明 |
| --- | --- | --- | --- |
| `t-10001` | `pro` (50 QPS / 100k req/day / 5M tokens/day / 100 并发流) | `ak_live_demo_10001_primary` | 全部演示 Agent/Model/Tool 权限 |
| `t-10001` | 同上 | `ak_live_demo_10001_support` | 仅 `support-bot`、搜索/天气/邮件和 `gpt-4o-mini` |
| `t-10002` | `free` (5 QPS / 1k req/day / 100k tokens/day / 5 并发流) | `ak_live_demo_10002_primary` | 仅 `support-bot`、`gpt-4o-mini` |

默认管理令牌 `dev-admin-token`，内部令牌 `dev-internal-token`，均可通过环境变量覆盖。

## 调用示例

以下请求走 APISIX 边缘；想直连数据面把 `9080` 换成 `8080` 即可。

Agent 非流式：

```bash
curl -s -X POST http://localhost:9080/v1/agent/run \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: t-10001' \
  -H 'X-Access-Key: ak_live_demo_10001_primary' \
  -H 'X-Trace-Id: trace-demo-1' \
  -d '{"agent_id":"support-bot","input":"How do I reset my password?","model":"gpt-4o-mini","max_tokens":128}'
```

SSE 流式：

```bash
curl -N 'http://localhost:9080/v1/agent/stream?agent_id=support-bot&input=hello&model=gpt-4o-mini&max_tokens=64' \
  -H 'X-Tenant-Id: t-10001' \
  -H 'X-Access-Key: ak_live_demo_10001_primary'
```

工具调用（工具也会二次校验租户工具白名单、Key scope 和 Agent 工具授权）：

```bash
curl -s -X POST http://localhost:9080/v1/tool/call \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: t-10001' \
  -H 'X-Access-Key: ak_live_demo_10001_primary' \
  -d '{"agent_id":"ops-bot","tool_name":"delete_account","arguments":{"account_id":"a1"}}'
```

LLM 直接调用（OpenAI 兼容，支持模型权重灰度、降级和流式）：

```bash
curl -s -X POST http://localhost:9080/v1/llm/chat/completions \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: t-10001' \
  -H 'X-Access-Key: ak_live_demo_10001_primary' \
  -d '{"model":"gpt-4o","messages":[{"role":"user","content":"hello"}],"stream":true}'
```

WebSocket：

```bash
BASE_URL=ws://localhost:9080 java scripts/WebSocketSmoke.java
```

可运行端到端脚本会检查非流式、SSE、LLM、配额、工具权限和错误码：

```bash
BASE_URL=http://localhost:9080 node scripts/e2e.mjs
```

演示用的故障注入头（仅当 `gateway.demo.allow-mock-headers=true` 时透传）：

```bash
-H 'X-Mock-Fault: agent-5xx'            # Agent 503
-H 'X-Mock-Fault: agent-timeout'        # Agent 超时
-H 'X-Mock-Fault: stream-error'         # SSE 中途报错
-H 'X-Mock-Fault: stream-ttft-timeout'  # SSE 不返回首包
-H 'X-Mock-Fault: llm-primary-5xx'      # 仅 primary 模型路由 503
-H 'X-Mock-Fault: tool-5xx'             # 工具 503
```

## 已实现能力

### 多租户和鉴权

- 租户（Active/Disabled）、配额模板、按租户覆盖策略；
- 多 Access Key：启停、过期时间、轮换（可设宽限期）、撤销；Key 仅保存 SHA-256 摘要，明文只返回一次；
- `X-Tenant-Id + X-Access-Key`，也兼容 `Authorization: Bearer`；租户不匹配返回 401；
- Key scope：限制可访问的 Agent / Tool / Model；IP 白名单（IPv4、CIDR、IPv6、IPv4-mapped IPv6）；租户禁用、Key 禁用/过期/撤销分别返回 401/403；
- Access Key 结果进入 Redis 短 TTL 缓存；失效时控制面主动删 key 缓存，数据面在快照版本变化时清空本地兜底缓存；
- 所有管理写操作记录 MySQL 审计日志；高风险工具调用同时发 Kafka 审计事件。

### 限流与配额

- 全局限流 + 租户 QPS：Redis Lua 令牌桶，原子执行；返回 `Retry-After`；
- 可选排队：`queue_on_rate_limit=true` 时对非流式请求按 `retry_after_ms` 重试，受 `queue_max_wait_ms` 上限约束；SSE 永不排队；
- 每日请求配额（自然日）和每日 Token 配额；日期按 `gateway.quota.zone`（默认 Asia/Shanghai）计算；
- Token 配额采用预占-结算-释放：
  1. 按 `input`/`messages` 与 `max_tokens` 估算预占；
  2. 上游返回真实 `usage` 后多退少补；
  3. SSE/WS 中断、超时或报错时释放预占；
- 并发 SSE/WS 连接限制：Redis sorted set 记录连接 ID + 时间戳，过期连接自动清理；
- Redis 故障时：默认降级为单实例内存存储（`fail_open_on_store_error=true`），也可关闭降级返回 503；降级计数进入指标。

### 熔断与降级

- 租户级熔断器（隔离单个租户的持续错误不影响其他租户）；
- Agent 路由、Model 路由、Tool 路由各自熔断；默认规则：10 秒窗口内至少 20 次请求且错误率 > 30%，或连续 20 次失败 → 打开 30 秒 → 半开探测 2 次；
- 熔断状态在 Redis 中共享，键使用 hash tag 组织（`cb:{scope}:state/ok/fail`），单实例降级时使用本地状态；
- 降级顺序：
  - Agent：主路由熔断/连接失败 → `fallback_url`（例如简化 RAG）；
  - Model：主模型组熔断/上游 5xx → `fallback_model` 组（要求租户和 Key 都允许该降级模型）；
  - 所有路由不可用 → 503 `CIRCUIT_OPEN` / `TENANT_CIRCUIT_OPEN`，带 `Retry-After`；
- 首包超时：连接、上游响应头、首个 SSE 数据块、整体请求超时分别配置；流式错误以 `event: error` 告知客户端。

### 路由

- 按 `tenant_id + agent_id` 选择租户专属路由（存在时覆盖全局路由），支持权重；
- Model 路由按权重灰度（例如 80/20 主备 provider），支持 `fallback_model` 降级；
- 工具调用需同时通过租户工具权限、Key scope、Agent 工具授权；未知/未授权分别返回 403/404；
- HITL：开启 `hitl_enabled` 且工具风险等级达到阈值时，不直接执行工具，转发到 `/hitl/review`，返回 202；
- 所有下游请求注入 `tenantId`、`agentId`、`model`、`traceId`、`traceparent`、requestId 等可信头；客户端凭证不出网关；
- SSE/WS 透传：数据面不重编码帧，只旁路解析 usage；支持客户端→上游、上游→客户端双向 WS 帧。

### 可观测与异步

- 数据面指标均带 `tenant_id`、`agent_id`、`model`、`route`、`status` 等标签：请求量/耗时、TTFT、token、限流、配额耗尽、熔断打开、上游失败、SSE/WS 连接数、存储降级、配置版本；
- Kafka topic：`agent-gateway-usage`、`agent-gateway-audit`；
- Kafka 不可用时事件落本地 spool 文件，后台按序补发（已实测断 Kafka 后重放）；
- Kafka 消费端通过 `CommonErrorHandler` 在 ClickHouse 故障时无限退避重试并持有 offset，避免默认错误处理器跳消息；格式/校验错误不无限重试；
- ClickHouse 使用 `ReplacingMergeTree(occurred_at)` + `FINAL` 查询，重复投递最终去重；H2 模式主键去重；
- OpenTelemetry：生成/透传 W3C `traceparent`，所有日志、错误体、用量/审计事件携带 traceId；OTLP Span 收集作为可选部署扩展（当前未启用 collector，下文“已知边界”说明）。

## API 摘要

客户端入口（鉴权头：`X-Tenant-Id` + `X-Access-Key`）：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/v1/agent/run` | Agent 非流式执行 |
| GET | `/v1/agent/stream` | Agent SSE 流式执行 |
| GET | `/v1/agent/ws` | Agent WebSocket 透传 |
| POST | `/v1/tool/call` | 工具二次鉴权调用 |
| POST | `/v1/llm/chat/completions` | OpenAI 兼容 LLM 代理，`stream=true` 走 SSE |
| GET | `/v1/quota/info` | 当前租户配额/用量 |

管理入口（`X-Admin-Token`）：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET/POST/PUT/DELETE | `/admin/v1/quota-templates` | 配额模板 |
| GET/POST/PATCH | `/admin/v1/tenants` | 租户列表/创建/更新 |
| PUT | `/admin/v1/tenants/{id}/permissions` | 覆盖租户权限和 Agent 工具授权 |
| PUT/DELETE | `/admin/v1/tenants/{id}/policy` | 租户策略覆盖/清除 |
| GET/POST | `/admin/v1/tenants/{id}/keys` | 密钥列表/创建 |
| POST | `/admin/v1/keys/{id}/rotate|disable|enable|revoke` | 密钥生命周期 |
| GET/POST/PUT/DELETE | `/admin/v1/routes/agents|models|tools` | 路由 CRUD |
| GET/PUT | `/admin/v1/policies/global` | 全局策略（仅全局字段） |
| GET | `/admin/v1/audit` | 控制面审计 |
| POST/GET | `/admin/v1/config/publish`, `/admin/v1/config/current` | 快照发布/读取 |

内部入口（`X-Internal-Token`，只部署在控制面/数据面内网）：

- `POST /internal/v1/auth/introspect`：Key 校验与作用域信息；
- `GET /internal/v1/config/current`：数据面配置回源；
- 消费服务：`POST /internal/v1/events/usage|audit`。

更完整的请求/响应字段见 [docs/api.md](docs/api.md)。

## 运行配置

- `gateway-control-plane`：`local`（H2，无 Redis，seed 开）与 `prod`（MySQL，Redis，seed 默认关）；
- `gateway-data-plane`：`local`（无 Redis、HTTP 事件、Mock 头透传）与 `prod`（Redis、Kafka、HTTPS 默认开启）；
- `gateway-metrics-consumer`：`local`（H2、Kafka 关闭）与 `prod`（ClickHouse、Kafka 开启）；
- 主要环境变量、Redis key 设计、ClickHouse DDL 和故障预案见 [docs/operations.md](docs/operations.md) 与 [docs/architecture.md](docs/architecture.md)。

## 测试与验收

```bash
# 全部单元/集成测试
mvn test

# E2E（需要已启动的控制面 + 数据面 + Mock 上游）
node scripts/e2e.mjs
BASE_URL=http://localhost:9080 node scripts/e2e.mjs
java scripts/WebSocketSmoke.java
```

当前测试结果（2026-12-22，本机 Windows + JDK 21.0.10 + Maven 3.9.14）：

- `mvn test`：**78 tests, 0 failures, 0 errors**（4 控制面 + 18 数据面 + 33 消费端 + 23 Mock）；
- 真实依赖（Docker 中的 MySQL 8.4.13、Redis 7、Kafka 7.4.14、ClickHouse 25.12、APISIX 3.13 + etcd 3.5.18）下完成：
  - Flyway MySQL 建表与初始化数据；
  - Redis Lua 限流/配额/熔断/鉴权缓存与失效；
  - Kafka → ClickHouse 用量/审计消费；
  - APISIX Admin 动态同步与 `/v1/*` 转发（含 SSE、WebSocket）；
  - Kafka 中断时 spool 落盘与恢复重放；
  - ClickHouse 中断时消费端持锁重试、恢复后追平 offset；
  - 控制面停机时数据面继续服务；Redis + 控制面同时停机时从本地缓存降级继续服务（本机实测）。
- `docker compose config` 校验通过，`docker compose build` 成功产出 4 个服务镜像；未在本机做完整 `docker compose up` 全栈编排（依赖已逐项真实联调）。

详细命令、输出和未验证项见 [docs/verification.md](docs/verification.md)。

## 模块结构

```text
gateway-common            共享模型：快照/策略/鉴权/事件/错误
gateway-control-plane     控制面（Spring MVC + JPA + Flyway + Redis + APISIX Admin）
gateway-data-plane        数据面（Spring WebFlux + Reactor Netty + Redis Lua）
gateway-metrics-consumer  消费端（Kafka + ClickHouse/H2 + 查询 API）
gateway-mock-upstreams    Agent/Tool/LLM/HITL Mock
demo-ui/                  本地演示控制台（无依赖 Node 代理 + 原生 HTML/CSS/JS）
deploy/                   APISIX / Prometheus / Grafana 配置
scripts/                  E2E 与 WebSocket smoke
docs/                     架构、API、运维、验证记录
```

## 已知边界与生产扩展

- **数据面位置**：APISIX 是动态配置的边缘层，Agent 策略在 Java 数据面；没有把所有逻辑做成 APISIX Lua 插件。见上文“数据面选型说明”。
- **认证方式**：当前完整实现 Access Key（可选 Bearer）；JWT/JWKS 是可扩展点，没有在本次实现。
- **Token 估算**：预占是语言无关的启发式估算；结算以上游返回的真实 usage 为准，没有 usage 时才回退估算。
- **SSE 回退边界**：已经输出首字节后无法安全重试，因此 SSE/WS 的降级只发生在连接/首包之前；首包超时或中途错误会释放预占并结束流。
- **WebSocket 鉴权时机**：WebSocket 在升级后校验并关闭（policy violation / bad data），不是升级前 HTTP 401；HTTP 接口均返回标准 401/403。
- **OpenTelemetry**：trace context 透传和 traceId 贯穿已实现；OTLP span exporter/collector 未在本环境启用，生产可接入 Java agent 或 OTel SDK。
- **生产高可用**：Compose 是单机演示拓扑；MySQL 主从、Redis Cluster、Kafka 多副本、NLB/SLB、多可用区部署属于部署层工作。Redis key 已按 hash tag 设计以兼容 Cluster。
- **账单**：明细与 JSON 查询在 ClickHouse；MySQL 当前存租户/策略/路由/审计元数据，没有另建 MySQL 账单汇总表。可按 `docs/operations.md` 的 ClickHouse SQL 接入结算任务。
- **压测**：提供 `scripts/e2e.mjs` 和 `docs/verification.md` 中的压测要点；未声称任何容量/SLA 数字。

## License

[MIT](LICENSE)
