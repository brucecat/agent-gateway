# 验证记录

验证日期：2026-12-22（Asia/Shanghai）。  
环境：Windows、JDK 21.0.10、Maven 3.9.14、Docker Desktop（Docker Engine 29.4.0，16 CPU / 8 GB 分配给 Docker）、Node 20.19.5。  
说明：本文件只记录实际执行并看到产物/状态的结果；未执行的项单列在“未验证/限制”。

## 1. 自动化测试

命令：

```bash
mvn test
```

结果：**78 tests, 0 failures, 0 errors, 0 skipped**。

| 模块 | 测试数 | 覆盖点 |
| --- | --- | --- |
| gateway-control-plane | 4 | Flyway/H2、租户/Key 生命周期、策略覆盖、路由与快照 |
| gateway-data-plane | 18 | Token 估算/SSE 解析、IP 匹配、限流/配额存储、配额服务、熔断、用量结算、清理与响应取消解耦 |
| gateway-metrics-consumer | 33 | H2/ClickHouse 存储、Kafka 条件装配、HTTP 查询、重复/失败场景 |
| gateway-mock-upstreams | 23 | Agent/Tool/LLM/HITL、SSE/WS 原始帧、故障注入 |

## 2. E2E 脚本

### 2.1 直连数据面

```bash
cd agent-gateway
node scripts/e2e.mjs
```

当前结果：

```text
Agent Gateway E2E target: http://localhost:8080
PASS missing credentials -> 401
PASS admin API without token -> 401
PASS agent run + trace header - total_tokens=42
PASS quota info
PASS tool call
PASS per-agent tool grant denies privilege escalation
PASS access-key scope denies tool
PASS agent SSE stream - 1015 bytes
PASS LLM non-stream
PASS LLM SSE stream

E2E PASS: 10 checks passed against http://localhost:8080
```

带限流检查（`E2E_RATE_LIMIT=1`）时额外通过：

```text
PASS tenant QPS rate limiting - 429=7/12
E2E PASS: 11 checks passed against http://localhost:8080
```

### 2.2 经 APISIX 边缘

```bash
BASE_URL=http://localhost:9080 node scripts/e2e.mjs
```

结果：**10 checks passed**，覆盖非流式 Agent、SSE、LLM 非流式/流式、工具权限、trace 响应头。  
WebSocket：

```bash
BASE_URL=ws://localhost:8080 java scripts/WebSocketSmoke.java
BASE_URL=ws://localhost:9080 java scripts/WebSocketSmoke.java
```

两边均输出 `WEBSOCKET_SMOKE_OK frames=13 usage_frame=true`。

### 2.3 本地演示控制台（demo-ui）

在本机 `local` profile 起四个后端后，运行 `node demo-ui/server.mjs`，通过 Chrome 打开 `http://127.0.0.1:4173` 实际操作：

- 页面状态灯显示 Data Plane / Control Plane / Consumer / Mock 四个服务均在线；
- 点击 Agent JSON 请求：返回 `200 OK`，Agent 回答展示在响应区，同时显示 42 tokens、路由 `agent:support-bot:1` 和 trace；
- 切到 SSE 模式：流式响应完成后显示正文、`200 OK`、SSE、耗时和 usage；
- 工具调用默认 `ops-bot / delete_account`：返回 200 与删除结果；高风险工具成功调用后，刷新审计可在最近审计看到 `CRITICAL` 级别的 `TOOL_CALL` 记录；
- 配额面板随请求更新，最近请求列表过滤掉页面自身的 `/v1/quota/info` 轮询事件；
- 页面截图保存在 [assets/local-console.png](assets/local-console.png)。

## 3. 真实依赖联调

以下组件全部用本机 Docker 容器真实启动（非测试替身），运行数据面/控制面/消费端的 `prod` profile：

| 组件 | 镜像/版本 | 验证 |
| --- | --- | --- |
| MySQL | `mysql:8.4`（8.4.13） | Flyway 建 14 张表；控制面使用 MySQL 完成租户/路由/密钥/策略/快照操作；version 列从 1 递增到 11 |
| Redis | `redis:7` | 快照读写、auth cache、Lua 限流/配额/熔断、Key 禁用时 auth cache 删除（key 数 2→1）、TTL 正常 |
| Kafka | `confluentinc/cp-kafka:7.4.14` + ZooKeeper 3.8 | 数据面发送 usage/audit；消费端订阅、分区分配；topic 自动创建 |
| ClickHouse | `clickhouse/clickhouse-server:25.12` | 明细真实写入/查询；发现并修复 DateTime64 JSONEachRow 时间格式；用量汇总与审计查询返回真实记录 |
| APISIX + etcd | `apache/apisix:3.13.0-debian` + `quay.io/coreos/etcd:v3.5.18` | 控制面发布后 Admin API 出现 upstream + `/v1/*` route；经 9080 的 Agent/SSE/WS 成功 |

### 3.1 MySQL

控制面 `prod` 启动日志：

```text
Migrating schema `agent_gateway` to version "1 - init"
Successfully applied 1 migration to schema `agent_gateway`, now at version v1
Started ControlPlaneApplication
Published config version 1 (redis=true, apisix=false)
```

后续发布/快照版本随管理操作递增；数据面日志出现 `Applied gateway config version N`（本地缓存/Redis 有更新时）。

### 3.2 Redis

实际观察到的 key 示例（一次请求后）：

```text
gateway:config:current
gateway:config:version
gateway:config:current:v1
auth:key:ff06ca3e...      # 值为 AuthIntrospection JSON
tenant:{t-10001}:qps:window
tenant:{t-10001}:req:daily:20261222
tenant:{t-10001}:token:daily:20261222
tenant:{t-10001}:sse:conn
gateway:qps:global
cb:{t:t-10001:tenant}:ok
cb:{t:t-10001:agent:support-bot:1}:state
```

Key 禁用实验：

1. 先请求一次 `t-10002`，Redis 中 `auth:key:*` 数量 2；
2. 管理接口禁用 Key，数量变为 1；
3. 立即请求返回 403；
4. 重新启用后恢复 200。

### 3.3 熔断

通过管理 API 将 `t-10001` 策略覆盖为低阈值（`circuit_min_requests=2`、错误率 0.3、连续失败 2、打开 30 秒），发送 `X-Mock-Fault: agent-5xx`：

- 第 1 个请求 502；
- 之后请求 503，Redis 中租户/Agent 熔断状态为 `OPEN`，租户熔断指标 `agent_gateway_circuit_open_total{scope="tenant"}` 递增；
- 规则恢复后清除覆盖，请求恢复 200。

### 3.4 降级链路

通过 Admin API 新建 `t-fallback` 租户（仅用于演练）：

- Agent 路由 `fallback-bot` 主 URL 指向不可达的 `localhost:1`，fallback 指向 Mock `rag-fallback`；请求返回 200，响应头 `X-Gateway-Degraded: agent-fallback`，响应体是 Mock 的 RAG 降级回答；
- 模型路由 `broken-model` 主 URL 使用 `provider=primary`，`fallback_model=gpt-4o-mini`；带 `X-Mock-Fault: llm-primary-5xx` 的请求返回 200，`X-Gateway-Model: gpt-4o-mini`、`X-Gateway-Degraded: model-fallback`。

### 3.5 配额/流式语义

- 普通 Agent SSE / LLM SSE 经重建后的数据面运行后：`daily_token_reserved=0`，`active_sse_connections=0`，token 已结算为 `used`；
- `X-Mock-Fault: stream-error`：响应出现 `event: error` + `STREAM_ERROR`；请求前后 `daily_request_used` 不变、`reserved` 不变（为 0），确认失败释放了预占/日请求；
- `X-Mock-Fault: stream-ttft-timeout` + `first_token_timeout_ms=1000`：约 1.17 秒后返回 504，body 为 `FIRST_TOKEN_TIMEOUT`；
- HITL：临时设置 `hitl_enabled=true`，调用 `ops-bot` / `delete_account` 返回 202、`X-Gateway-HITL: true`、body `PENDING_REVIEW`；删除覆盖后恢复直连。

> 调试中发现：Node E2E 在收到 `[DONE]` 后立即取消响应体时，配额/熔断清理作为响应链的一部分会被 Reactor 取消，偶发留下 `r:*` Token 预占和连接槽。修复后 `UsageService` 把清理作为独立订阅启动，不随响应取消；新增单测 `quotaCleanupOutlivesTheResponseSubscription`。修复后复跑 Node E2E、stream-error 等路径，均得到 `daily_token_reserved=0`、`active_sse_connections=0`。

## 4. 故障演练

### 4.1 控制面停止

停止控制面进程（Redis 仍运行），经 APISIX 调用 Agent：**200**。说明 Redis auth cache + 版本化快照足以让数据面在控制面短暂不可用时继续服务。

### 4.2 Redis + 控制面同时停止

先正常请求预热本地缓存，再停 Redis（控制面已停），请求经 APISIX 返回 **200**（因 Redis/控制面连接超时，端到端约 6 秒）。之后 Redis 重启，`/v1/quota/info` 仍可返回。说明本地 auth cache、快照和内存配额/熔断 fallback 生效。

### 4.3 Kafka 中断

停止 Kafka 后请求返回 **200**（约 0.67 秒）；等待后 `data/spool/usage-*.json` 出现（580 字节）。恢复 Kafka 后等待重放，spool 文件数为 0，ClickHouse 用量行数增加。数据面日志中有 Kafka 发送超时与 spool 警告，确认走的是失败重放路径。

### 4.4 ClickHouse 中断

停止 ClickHouse 后发送一条 Agent 请求：

- Kafka consumer group 的 `CURRENT-OFFSET=47`、`LOG-END-OFFSET=48`、`LAG=1`；
- 消费端持续输出 `Record in retry and not yet recovered` / `Seeking to offset 47`，没有跳过该记录；
- 重启 ClickHouse 后 offset 追到 48、lag=0，ClickHouse 行数增加。

这验证了新增的 `CommonErrorHandler` 无限退避重试确实持有 offset，而不是默认有限重试后提交并丢消息。

## 5. 容器化与配置校验

```bash
docker compose config --quiet   # exit 0
docker compose build           # 见下方
```

- `docker compose config` 校验通过，服务列表包含 13 个容器。
- 通过 `docker compose build` 实际成功构建了 **4 个服务镜像**（控制面/数据面/消费端/Mock），Dockerfile 的 Maven 构建层缓存后在后续镜像中复用；
- 未在本机执行完整的 `docker compose up` 全栈编排（本机已运行多套其他容器，内存/端口受限）；外部依赖、各服务打包和真实交互已按上文单独实测，Compose 配置本身通过解析校验。
- Compose 的 healthcheck 命令已在本机容器中逐项核对：MySQL ping、Kafka topic list、etcd endpoint health、APISIX Admin 端口 TCP、ClickHouse client 查询均通过。

## 6. 未验证/限制

- 未做 5 个镜像全部 `docker compose up` 的联调运行；单机 Compose 拓扑未做长时间稳定性/重启回归；
- 未启用 OpenTelemetry collector/Java agent 做 OTLP span 导出验证；只验证了 W3C `traceparent` / `X-Trace-Id` 和 traceId 的生成/透传；
- 未实现 JWT/JWKS 认证；
- 未实现 MySQL 账单汇总表与多租户账单结算；明细在 ClickHouse；
- 未验证 Redis Cluster、Kafka 多副本、MySQL 主从/多可用区、跨区域多活；
- 未进行正式容量/延迟压力测试，未给出 SLA 数字；
- 未验证 APISIX 插件化配额/熔断链路（配额/熔断在 Java 数据面；APISIX 是动态配置的边缘层）。
