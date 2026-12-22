# gateway-metrics-consumer

Async usage/audit event consumer with two ingest paths (Kafka and HTTP fallback),
ClickHouse or H2 storage, tenant-scoped query API and Prometheus counters.
Spring Boot 3.5.13 / Java 21 / Spring MVC. Listens on port **8082**.

## Endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/internal/v1/events/usage` | `X-Internal-Token` | Ingest one `UsageEvent` JSON; `202 {"accepted":true,"event_id":"..."}` |
| POST | `/internal/v1/events/audit` | `X-Internal-Token` | Ingest one `AuditEvent` JSON; same response |
| GET | `/analytics/v1/usage/summary?tenant_id=&from=&to=` | `X-Admin-Token` | Aggregates over `[from, to)`; defaults `to=now`, `from=to-24h`; effective range is echoed |
| GET | `/analytics/v1/usage/recent?tenant_id=&limit=` | `X-Admin-Token` | Recent usage events, `occurred_at` descending; `limit` default 50, capped at 200 |
| GET | `/analytics/v1/audit/recent?tenant_id=&limit=` | `X-Admin-Token` | Recent audit events; same ordering and limit rules |
| GET | `/actuator/health`, `/actuator/info`, `/actuator/prometheus` | none | Actuator endpoints |

- `from`/`to` are ISO-8601 instants, e.g. `2026-01-01T00:00:00Z`.
- Missing/wrong token returns `401` with `{"error":{"code":"UNAUTHORIZED","message":"..."}}`.
- Invalid events or parameters return `400` (`INVALID_EVENT` / `MALFORMED_JSON` / `BAD_REQUEST`).
- Storage failures return `503` (`STORAGE_UNAVAILABLE`) and are never swallowed.
- Re-ingesting the same `event_id` returns `202` again and does not duplicate data
  (H2 primary key; ClickHouse `ReplacingMergeTree(occurred_at)` + `FINAL` reads — see below).
- HTTP ingest works even when Kafka is enabled (replay/testing entry point).

## Configuration

Defaults in `application.yml` behave like `local` (`spring.profiles.default=local`):
H2 file storage, Kafka disabled. `application-prod.yml` selects ClickHouse, enables
Kafka and maps environment variables.

| Property | Default | Notes |
|---|---|---|
| `gateway.internal-token` | `dev-internal-token` | env `GATEWAY_INTERNAL_TOKEN`; override in real deployments |
| `gateway.admin-token` | `dev-admin-token` | env `GATEWAY_ADMIN_TOKEN`; override in real deployments |
| `gateway.storage.mode` | `h2` | `h2` or `clickhouse` |
| `spring.datasource.url` | `jdbc:h2:file:./data/analytics;MODE=MySQL;AUTO_SERVER=TRUE` | H2 mode only; tests use in-memory |
| `gateway.storage.clickhouse.url` | `http://localhost:8123` | env `CLICKHOUSE_URL` |
| `gateway.storage.clickhouse.database` | `agent_gateway` | env `CLICKHOUSE_DATABASE` |
| `gateway.storage.clickhouse.username` / `password` | `default` / empty | env `CLICKHOUSE_USER` / `CLICKHOUSE_PASSWORD` |
| `gateway.storage.clickhouse.connect-timeout` / `request-timeout` | `3s` / `10s` | env `CLICKHOUSE_CONNECT_TIMEOUT` / `CLICKHOUSE_REQUEST_TIMEOUT` |
| `gateway.kafka.enabled` | `false` | `true` only when Kafka listens/creates topics |
| `gateway.kafka.bootstrap-servers` | `localhost:9092` | env `KAFKA_BOOTSTRAP_SERVERS` |
| `gateway.kafka.usage-topic` / `audit-topic` | `agent-gateway-usage` / `agent-gateway-audit` | env `GATEWAY_KAFKA_USAGE_TOPIC` / `..._AUDIT_TOPIC` |
| `gateway.kafka.group-id` | `agent-gateway-metrics-consumer` | env `GATEWAY_KAFKA_GROUP_ID` |
| `gateway.kafka.concurrency` | `1` | listener concurrency per topic (env `GATEWAY_KAFKA_CONCURRENCY`) |
| `gateway.kafka.partitions` / `replicas` | `1` / `1` | topic definitions when Kafka is enabled |

Kafka listener/value deserializers are `StringDeserializer`, `auto-offset-reset=earliest`,
manual ack container mode (`record`).

## Storage

### H2 (default / fallback)

- `JdbcTemplate` with tables `usage_event` and `audit_event`, primary key `event_id`.
- Schema resource: `src/main/resources/db/h2-schema.sql`, executed at startup by
  `H2StorageConfiguration` (no Flyway).
- DataSource is created only in H2 mode; `DataSourceAutoConfiguration` is excluded so
  ClickHouse mode never opens an H2 file.

### ClickHouse

- Uses `java.net.http.HttpClient` only (no JDBC driver). Inserts use
  `INSERT ... FORMAT JSONEachRow` with rows JSON-encoded by Jackson (string fields escaped);
  selects send SQL in the body and bind values as `param_*` HTTP query parameters.
- DDL lives in `src/main/resources/clickhouse/init.sql`:
  `usage_events` and `audit_events`, `ReplacingMergeTree(occurred_at)`, `ORDER BY (event_id)`,
  `DateTime64(3)` timestamps. Apply once, e.g.
  `curl -sS 'http://localhost:8123/' --data-binary @clickhouse/init.sql`.
- **Idempotency design:** `ReplacingMergeTree` keeps the row with the highest
  `occurred_at` per `event_id` once parts merge; every read uses `FINAL` so duplicates are
  already collapsed at query time. ClickHouse cannot reject a duplicate synchronously over
  HTTP, so `saveUsage`/`saveAudit` report "newly stored" for every insert; duplicate
  `event_id` deliveries are still safe for query results.
- Connection errors / non-2xx responses are logged and thrown as `AnalyticsStoreException`
  (HTTP 503, Kafka listener retry).

## Kafka

Enabled only with `gateway.kafka.enabled=true` (`@ConditionalOnProperty`):

- `EventKafkaListeners` exposes `@KafkaListener` methods for both topics; message value is
  the event JSON string, parsed with the Spring `ObjectMapper`.
- `KafkaTopicConfiguration` declares a `KafkaAdmin` and `NewTopic` beans (usage/audit,
  configurable partitions/replicas, defaults 1/1).
- Failures are logged and rethrown to the listener error handler (retry); malformed messages
  and storage failures update the same counters as HTTP ingest.
- With Kafka disabled no listener, `NewTopic`, or admin beans are created, and Kafka's
  own `KafkaAdmin` initialization is turned off (`spring.kafka.admin.auto-create=false`),
  so no broker connection is attempted.

## Prometheus counters

Exposed at `/actuator/prometheus`:

| Metric | Meaning |
|---|---|
| `agent_gateway_consumer_usage_events_total` | accepted usage events (HTTP + Kafka, including duplicates) |
| `agent_gateway_consumer_audit_events_total` | accepted audit events |
| `agent_gateway_consumer_tokens_total{direction="input|output|total"}` | tokens of newly stored usage events (duplicates excluded in H2 mode) |
| `agent_gateway_consumer_duplicates_total` | events recognized as idempotent duplicates (H2 mode) |
| `agent_gateway_consumer_store_failures_total` | storage read/write failures |
| `agent_gateway_consumer_ingest_failures_total` | rejected payloads / malformed JSON / 401 ingest attempts |

## Build & test

```bash
mvn -pl gateway-metrics-consumer -am test
```

The tests run with H2 in-memory and Kafka disabled (`@ActiveProfiles("test")`); they cover
HTTP ingest/auth, summary/recent queries, idempotency, audit ingest, Prometheus counters,
Kafka conditional wiring and the ClickHouse HTTP client/store against an in-process stub
server. No real broker or ClickHouse server is required.
