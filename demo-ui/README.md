# 本地演示控制台

`demo-ui` 是 Agent Gateway 的本地交互界面：原生 HTML/CSS/JS + 一个无依赖 Node 代理。它把浏览器的同源请求转发到真实后端，避免为了本地演示给生产服务加 CORS 配置。

## 启动

先按根目录 [README](../README.md) 的“无外部依赖的本地 Mock 运行”启动四个 Java 服务，然后：

```bash
node demo-ui/server.mjs
```

打开 <http://127.0.0.1:4173>。需要 Node.js 20+，不需要 `npm install`。

也可以直接用 `npm start`（目录内执行）。

## 代理映射

| 浏览器请求 | 实际后端 | 说明 |
| --- | --- | --- |
| `/v1/*` | `DATA_PLANE_URL`（默认 `http://127.0.0.1:8080`） | 透传租户和 Access Key，支持 SSE 流式 |
| `/analytics/*` | `CONSUMER_URL`（默认 `http://127.0.0.1:8082`） | 自动附加本地 demo `X-Admin-Token` |
| `/admin/*` | `CONTROL_PLANE_URL`（默认 `http://127.0.0.1:8081`） | 自动附加本地 demo `X-Admin-Token` |
| `/api/health` | 4 个服务的 `/actuator/health` | 页面状态灯 |
| 其他路径 | `public/` 静态文件 | 单页控制台 |

默认 `X-Admin-Token` 是 `dev-admin-token`，可通过 `DEMO_ADMIN_TOKEN` 覆盖。这个代理只用于本地演示，不要把 4173 暴露到不可信网络。

## 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `DEMO_UI_HOST` | `127.0.0.1` | 监听地址 |
| `DEMO_UI_PORT` | `4173` | 本地访问端口 |
| `DATA_PLANE_URL` | `http://127.0.0.1:8080` | 数据面 |
| `CONTROL_PLANE_URL` | `http://127.0.0.1:8081` | 控制面 |
| `CONSUMER_URL` | `http://127.0.0.1:8082` | 指标消费/查询 |
| `MOCK_UPSTREAM_URL` | `http://127.0.0.1:8089` | Mock 上游 |
| `DEMO_ADMIN_TOKEN` | `dev-admin-token` | 查询 `/analytics` 和 `/admin` 时附加 |
| `DEMO_ENVIRONMENT` | `本地演示环境` | 页头环境名称 |
| `DEMO_PROFILE` | `local` | 页头 profile 短标签 |
| `DEMO_DETAIL` | `H2 · HTTP events · Mock upstreams` | 页头 profile 详情 |
| `DEMO_NOTE` | 生产 profile 可切换说明 | 页头环境说明 |
| `DEMO_FOOTER` | Local profile 说明 | 页脚运行模式说明 |

后端都在默认端口时不需要设置任何变量。如果使用 Docker Compose，也可以继续使用默认映射；若改了宿主端口，用上面的变量指定即可。

当后端使用远端 MySQL/Redis 时，可以只改 `DEMO_*` 环境变量，让页头准确显示当前运行方式；这些变量不会改变代理目标：

```bash
DEMO_ENVIRONMENT='公共 Docker 环境' \
DEMO_PROFILE='remote' \
DEMO_DETAIL='MySQL 8.4 · Redis 7 · Consumer H2 · HTTP events' \
DEMO_FOOTER='MySQL/Redis 已迁移到公共 Docker；Consumer 使用本地 H2，事件走 HTTP。' \
node demo-ui/server.mjs
```

## 页面功能

- 租户切换（`t-10001` pro / `t-10002` free），带演示 Access Key；
- Agent JSON 与 SSE 流式请求，支持 `max_tokens`、模型、Agent 和故障注入；
- 工具调用（含 `delete_account` 高风险工具），结果区显示权限错误或 HITL 响应；
- 配额进度、最近请求与最近审计（读取消费端）；
- 后端服务在线状态。

本地 `local` profile 不连接 Redis/Kafka/ClickHouse，页面顶部明确标注 `H2 · HTTP events · Mock upstreams`；要验证生产依赖，请使用根 README 的 Docker Compose 路径并在后端选择 `prod` profile。
