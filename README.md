# 跨源联邦查询网关

按《跨源联邦查询应用技术选型 v2》的推荐方案实现：**Java 自研轻量网关 + Trino 联邦主引擎**。

问数编排为 **Spring AI Alibaba StateGraph** 上的 Dify 风格 DAG：每个块声明输入/输出参数，下游只引用上游出参。DataInsight 块内仍用 AgentScope 调只读 SQL。本体三条路径见 `docs/stardog-aligned-feature-list.md`；非本体拆除规划见 `docs/non-ontology-rebuild-plan.md`。

网关负责鉴权、审计、配额、结果缓存、SQL 解析改写和智能路由；跨源 JOIN 交给 Trino。控制台提供本体管理与智能问数，并支持评价、补充提示词与建议。

## 架构

```
HTTP /api/v1/query  ·  /api/v1/ask (SSE)
        │
        ▼
┌────────────────── 自研网关（Java 21 / Spring Boot） ──────────────────┐
│ Bearer 鉴权 / 配额 / 审计 / 结果缓存                                    │
│ Calcite 解析 · Kafka 落湖映射 · vector_search() 两阶段召回            │
│ 路由：单源直连 MySQL/PG/CK/Doris → 跨源 Trino                         │
│ 本体（Jena TDB2）· 元数据 · Spring AI Alibaba 问数 DAG              │
└───────────────┬───────────────────┬──────────────────────────────────┘
                │                   │
         直连 JDBC              Trino
         MySQL/PG/CK            mysql / postgresql / clickhouse / …
```

设计评估见 [`docs/design-review.md`](docs/design-review.md)；本体设计见 [`docs/ontology-design.md`](docs/ontology-design.md)；本地账号见 [`docs/auth.md`](docs/auth.md)；OIDC/JWT 见 [`docs/oidc.md`](docs/oidc.md)；嵌入 ADR 见 [`docs/adr/0001-term-embedding.md`](docs/adr/0001-term-embedding.md)；发版见 [`docs/RELEASING.md`](docs/RELEASING.md)。`mvn verify` 会生成 CycloneDX SBOM（`target/bom.json`）。前端另跑 `npm run test:e2e`（Playwright 冒烟/视觉基线 + axe）。

## 快速开始

环境：JDK 21、Maven 3.9+、Node ≥ 22.12（与 CI / vitest 5 对齐）。需要一台 MySQL 作为网关配置库（`federal`），以及可选的 Trino。

```bash
cp .env.example .env   # 填写 FEDERAL_DB_* 等
# 或本地：
export FEDERAL_DB_URL='jdbc:mysql://127.0.0.1:3306/federal?sslMode=DISABLED&allowPublicKeyRetrieval=true&characterEncoding=utf8'
export FEDERAL_DB_USER=federation
export FEDERAL_DB_PASSWORD=federation

mvn test
mvn spring-boot:run
# 也可：SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run（见 application-dev.yml）

cd web && npm install && npm run dev
```

打开 http://localhost:5173 → **添加数据库** → 测试连接 → 保存。SQL 使用三部分表名：`catalog.schema.table`，例如 `mysql.shop.customer`。

数据源、元数据和模型配置存在配置库的 `fed_catalog`、`fed_meta_table`、`fed_meta_column`、`fed_llm`。问数记录、评价和建议在 `fed_ask_run`、`fed_ask_feedback`、`fed_ask_suggestion`；共享知识正本在 `fed_ask_knowledge`（问题向量在 Milvus，`MILVUS_URI`）；补充提示词在 `fed_ask_prompt`（全局≈Hermes `MEMORY.md`，个人≈`USER.md`）。本体图在 `data/tdb2`。

Docker Compose 分两套；**默认不启 Milvus**（`MILVUS_URI` 空则知识向量用进程内索引，不会静默假命中）：

| 文件 | 用途 |
|------|------|
| `docker-compose.yml` | 本地 MySQL + 网关（控制台打进镜像）；Trino 连远程；`--profile milvus` 加向量库 |
| `docker-compose.deps.yml` | 只起 MySQL（可选 Milvus），本机再 `mvn spring-boot:run` / `npm run dev` |
| `docker/trino/trinok8s.yaml` | 远程 Trino（K8s NodePort 30081） |

```bash
# 一键体验（打开 http://localhost:18080）
docker compose up -d --build

# 需要知识向量时再启 Milvus
docker compose --profile milvus up -d --build
# 并设置 MILVUS_URI=http://milvus:19530（或本机 http://127.0.0.1:19530）

# 本地开发只起依赖（MySQL :3307；Trino 用远程 trinok8s）
docker compose -f docker-compose.deps.yml up -d
docker compose -f docker-compose.deps.yml --profile milvus up -d   # 可选
# Trino：kubectl apply -f docker/trino/trinok8s.yaml 后设 TRINO_JDBC_URL=jdbc:trino://<节点IP>:30081
```

Milvus 为单机嵌入式 etcd + 本地存储（`docker/milvus/`），不另起 etcd/minio。

问数与控制台模型客户端均走 **AgentScope**（`dashscope` / `openai` 兼容 / `anthropic` 兼容扩展模块）。默认协议 `dashscope` + `qwen-plus`。仓库不再依赖 LangChain4j；CI 不依赖真实 Key。

## 接口

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/v1/query` | 执行 SQL |
| POST | `/api/v1/explain` | 只看网关路由和改写，不下发引擎 |
| GET | `/api/v1/catalogs` | 列出已注册数据源 |
| POST | `/api/v1/catalogs` | 新增数据源 |
| PUT | `/api/v1/catalogs/{name}` | 更新数据源 |
| DELETE | `/api/v1/catalogs/{name}` | 删除数据源 |
| POST | `/api/v1/catalogs/test` | 测试连接 |
| GET | `/api/v1/health` | 健康检查（含问数嵌入/pgvector 信号，无密钥） |
| GET | `/api/v1/auth/me` | 当前身份（Bearer / JWT） |
| GET | `/api/v1/llm/status` | 大模型是否已配置 |
| PUT | `/api/v1/llm/config` | 写入大模型配置 |
| POST | `/api/v1/ask` | 智能问数（SSE），首个事件 `run` 给出这次问数的记录号；可先发 `knowledge` 再短路作答 |
| GET | `/api/v1/ask/runs/{id}` | 一次问数的记录：问题、对话历史、回答、SQL、证据 |
| PUT | `/api/v1/ask/runs/{id}/rating` | 评价这次问数：`up` / `down`，`null` 撤销；`up` 会写入待审知识 |
| GET/POST/PUT/DELETE | `/api/v1/ask/suggestions/**` | 对问数的建议：提出、修改、管理员处置、删除；采纳去向 `knowledge`/`prompt`/`ontology` |
| GET/POST/PUT/DELETE | `/api/v1/ask/knowledge/**` | 共享知识正本；`POST .../search` 按问题召回已通过条目 |
| GET/POST/PUT/DELETE | `/api/v1/ask/prompts/**` | 补充提示词（`global`≈Hermes `MEMORY.md`，`personal`≈`USER.md`）；`POST .../{id}/activate` 生效；`POST .../proposals` 从反馈生成草稿 |
| POST | `/api/v1/ontology/draft` | 按表起草本体 |
| GET/POST/PUT/DELETE | `/api/v1/ontology/**` | 本体读写与推理 |
| PUT | `/api/v1/ontology/{name}/certified` | 审定概念/派生概念（问数优先） |
| GET/POST | `/api/v1/ontology/versions/**` | 本体快照与回滚 |

请求体：

```json
{
  "sql": "SELECT * FROM mysql.shop.customer",
  "parameters": {},
  "engine": null,
  "explain": false
}
```

`engine` 可强制指定 `trino` / `direct` / `spark`。鉴权始终开启：控制台走本地账号登录 / 注册（见 [`docs/auth.md`](docs/auth.md)），脚本带 `Authorization: Bearer <token>`：

| 用户 | 默认令牌环境变量 | 角色 |
|------|------------------|------|
| `demo` | `FEDERATION_DEMO_TOKEN` | `QUERY,ADMIN` |
| `reader` | `FEDERATION_READER_TOKEN` | `QUERY`（只读查询/问数） |

首次使用在控制台配置管理员，或用 `FEDERATION_ADMIN_USER` / `FEDERATION_ADMIN_PASSWORD` 在启动时创建；会话有效期 `FEDERATION_SESSION_TTL_HOURS`（默认 24）。写入数据源、元数据、本体、模型配置需要 `ADMIN`。可选 `OTEL_EXPORTER_OTLP_ENDPOINT` 导出 tracing。多实例吊销可配 `FEDERATION_SECURITY_REVOCATION_REDIS_URI`（或 `federation.security.revocation-redis-uri`）。问数术语嵌入可配 `FEDERATION_ASK_EMBED_ENDPOINT` / `FEDERATION_ASK_EMBED_API_KEY` / `FEDERATION_ASK_EMBED_MODEL`（OpenAI 兼容，含 NVIDIA NIM）；未配置时不做语义嵌入（禁止本地哈希）。术语向量默认 `FEDERATION_ASK_EMBED_STORE=both`（联邦库 + 落盘）。可选 pgvector：`FEDERATION_ASK_PGVECTOR_URL`、`FEDERATION_ASK_PGVECTOR_INDEX`（`hnsw`/`ivfflat`/`none`）。API 文档：`/swagger-ui.html`、`/v3/api-docs`。嵌入策略见 [`docs/adr/0001-term-embedding.md`](docs/adr/0001-term-embedding.md)；人工 AT 清单见 [`docs/a11y-checklist.md`](docs/a11y-checklist.md)。

## 示例

单源（网关直连 JDBC，catalog 为 DIRECT）：

```bash
curl -s localhost:18080/api/v1/query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT n_regionkey, count(*) AS cnt FROM clickhouse.tpch.nation GROUP BY 1"}'
```

跨源 JOIN（走 Trino）：

```bash
curl -s localhost:18080/api/v1/query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT c.name, n.n_name, r.r_name FROM mysql.shop.customer c JOIN clickhouse.tpch.nation n ON c.nationkey = n.n_nationkey JOIN postgresql.shop.region r ON n.n_regionkey = r.r_regionkey"}'
```

向量两阶段（默认内存召回演示；设置 `MILVUS_URI` 可切 Milvus REST）：

```bash
curl -s localhost:18080/api/v1/query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT p.name, v.score FROM vector_search('\''milvus.products'\'', '\''embedding'\'', :qvec, k => 3, filter => '\''category == \"phone\"'\'') v JOIN mysql.shop.products p ON p.id = v.id","parameters":{"qvec":[1.0,0.0,0.0]}}'
```

看路由：

```bash
curl -s localhost:18080/api/v1/explain \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT c.name, n.n_name FROM mysql.shop.customer c JOIN clickhouse.tpch.nation n ON c.nationkey = n.n_nationkey"}'
```

更多 SQL 见 `src/main/resources/demo.sql`。

## 路由规则

1. 用户指定 `engine`：按提示走（`spark` 返回 501）。
2. `SHOW CATALOGS`：网关本地列出已注册数据源。
3. 只涉及一个 `DIRECT` 且可 JDBC 直连的 catalog（mysql / postgresql / clickhouse / doris）：剥掉 catalog 前缀后直连。
4. 多 catalog，或 Iceberg / Hive / ES / Mongo / Redis / Kafka / Paimon / Lance：交给 Trino。
5. `vector_search(...)`：网关先召回 `(id, score)`，改写成 `VALUES` 再 JOIN。
6. `kafka.events.orders` 等可在 `federation.kafka-mappings` 中改写为湖表。

SQL 以 `EXPLAIN` 开头时，前缀会原样下发给引擎。`/explain` 只返回网关计划。

## 配置要点

| 变量 | 说明 |
|------|------|
| `FEDERAL_DB_URL` / `USER` / `PASSWORD` | 网关配置库（必填） |
| `TRINO_JDBC_URL` | Trino JDBC |
| `FEDERATION_DEMO_TOKEN` | demo 用户令牌（脚本用） |
| `FEDERATION_ADMIN_USER` / `PASSWORD` | 可选：启动时创建本地管理员（也可在控制台首次配置） |
| `FEDERATION_SESSION_TTL_HOURS` | 本地账号会话有效期（小时，默认 24） |
| `LLM_*` | 大模型初始值（也可在控制台写入 `fed_llm`） |
| `MILVUS_URI` | 默认 `http://127.0.0.1:19530`；知识库与 SQL `vector_search` 走 Milvus。设空可关（仅单测） |
| `FEDERATION_ASK_EMBED_ENDPOINT` | 知识/术语嵌入（OpenAI 兼容）；未配置禁止本地哈希；HTTP 失败亦不回退哈希 |

- Trino：远程部署见 `docker/trino/trinok8s.yaml`；catalog 权威在 MySQL（`fed_catalog`），网关 `CREATE/DROP CATALOG` 同步。详见 `docker/trino/README.md`。
- Doris 走 MySQL 协议直连（默认端口 `9030`）。
- Spark 路由已识别，PoC 未接执行器，调用返回 501。

## 开发

```bash
./scripts/verify-all.sh   # 对齐 CI：mvn verify + web lint/typecheck/test/build/e2e(+axe)
# 或分步：
mvn -B verify
cd web && npm ci && npm run lint && npm run typecheck && npm test && npm run build && npm run test:e2e
```

CI：`.github/workflows/ci.yml`（ubuntu-24.04；后端 `verify` + 前端 lint/typecheck/test/build/e2e）。License：Apache-2.0。

## 文档中尚未纳入默认 Compose 的部分

Hive Metastore、Iceberg REST、Doris、Milvus、Kafka、ES、Flink、Spark 可按选型文档继续加。网关侧 catalog 和改写入口已经留好。
