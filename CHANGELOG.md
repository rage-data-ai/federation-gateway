# Changelog

## Unreleased

### Changed

- 问数 DAG 改由 Spring AI Alibaba `StateGraph` 执行；块模型对齐 Dify，每块声明输入参数（selector/常量）和输出参数，SSE `node_start`/`node_finish` 带 `inputParams`/`outputParams`
- 文档收敛为现行说明：本体见 `docs/ontology.md`，问数见 `docs/ask.md`；删除已过时的设计稿、成熟度对照、Stardog 功能清单、AgentScope 重构规划和旧设计评估

### Fixed

- 直接映射为外键列同时生成数据属性；R2RML 解析同时识别 `rr:class` 与常量 `rdf:type` 类声明
- 令牌吊销 Redis 客户端改用 Jedis 8 的 `RedisClient`，适配 Spring Boot 4.2 解析到的 Jedis 8（`JedisPooled` 已移除）

### Added

- `POST /api/v1/ontology/nl-query` 改为 Voicebox 流程：抽概念、字面与 Milvus 链接、生成只查 TBox 的 SELECT，返回 SPARQL、结果、`concepts` 与 `linkedIris`
- 智能问数 few-shot 改为「问题 + 完整 SQL」，仍写入 Milvus `ask_knowledge`（schema 增加 `sql`；缺字段则重建并从知识正本重写已审核条目）；未短路时交给 insight
- 从已采集元数据生成直接映射或导入 R2RML，推出 OWL TBox，投影 `fed:` 注解，并同步写入 Milvus `ontology_terms`；控制台可生成、导入并查看 diff
- 本体快照与索引按完整 IRI 识别类 / 数据属性 / 对象属性；带 `/` 的 IRI 用 by-iri 接口编辑
- 本体健康检查：`GET /api/v1/ontology/health` + 控制台「健康检查」（映射缺口、未审定、孤儿实体等；见 `docs/ontology.md`）
- 本体版本 diff：`GET /api/v1/ontology/versions/{id}/diff` + 版本弹窗「对比」
- 敏感字段落库加密：`FEDERATION_SECRETS_KEY` + AES-GCM；启动幂等迁移 `fed_llm` / `fed_ask_embed` / `fed_catalog`
- 请求 ID：`X-Request-Id` + MDC `requestId`；日志 pattern 带 requestId
- Ask/预览 SSE 并发上限：`FEDERATION_ASK_MAX_CONCURRENT`（默认 32，超限 429）
- `fed_ask_run.app_id` 列与问数落库
- 本地会话 HttpOnly Cookie `FED_SESSION`；控制台令牌改存 sessionStorage + `credentials: include`
- 管理员 `POST /api/v1/users` 建号（自助注册关闭时的运维入口）
- ChatFlow 编排预览：`POST /api/v1/ask/preview` 可读草稿/脏图；SSE `node_start`/`node_finish`；编排页预览抽屉、节点与走过边高亮、出参检查；不落正式问数历史
- 本地账号：自助注册 / 密码登录（会话默认 24h、有请求续期）、管理员维护用户；控制台登录页与用户管理；见 `docs/auth.md`
- 问数对话历史：按登录用户列出并回看自己的会话（`/api/v1/ask/conversations`）
- 问数 ChatFlow 一期：可配置流程 / 发布应用；`POST /api/v1/ask` 支持 `appId`
- 问数流程画布：Vue Flow 可拖拽 DAG（节点/连线/分支条件）
- 问数应用增删改查入口：编辑名称/说明、删除（归档）；`DELETE /api/v1/apps/{id}`
- 智能问数 DAG 展开为知识库 / 本体 / 元数据 / SQL 洞察四阶段（运行仍折叠为一次 AskService）
- 知识库独立主菜单；类型 `smart_ask` / `general`；对话记忆窗口（开始节点 / 全局配置）
- DAG 调色板支持拖到画布添加节点
- ChatFlow 白盒拆跑：knowledge/ontology/metadata/insight 真实执行并按 outcome 选边；节点可配 `skills`（本体/知识/偏好/SQL）；`llm_chat` 可勾选工具技能
- ChatFlow 节点入参/出参（Dify 变量）：`sys.*`、`{{#nodeId.field#}}`、`config.inputs`、运行时变量池与 `vars` 事件；画布 Inputs/Outputs 面板
- 知识库页「召回测试」：直接测向量/内存命中与分数；`llm_chat` 可配记忆轮数、展示并自由绑定工具包；新增 `answer` 直接回答节点；问数过程展示变量出参

### Changed

- 自助注册默认关闭（`FEDERATION_REGISTRATION_OPEN`）；Swagger/OpenAPI 默认关闭（`SPRINGDOC_ENABLED`）
- `clarify` 边不再回落 `default`；内置智能问数 rev 23 为 ontology→metadata 显式 clarify 边
- 生产就绪加固：拒绝弱静态令牌启动（可 `FEDERATION_ALLOW_INSECURE_DEFAULTS`）；`/query` 只读 SQL；Actuator metrics 需鉴权；Ask SSE 错误脱敏与断开取消；ChatFlow 草稿所有权；未配 roles 默认仅 QUERY；健康检查探测联邦库；联邦库连接池 16
- ChatFlow 自由组装 DAG：`FlowRunner` 合并为单一 walker（取消 simple/whitebox 分叉）；任意合法边连接的节点图共用一次 beginRun；`node_start` 带解析入参、`node_finish` 带耗时与出参；预览抽屉与正式问数过程均展示节点运行详情
- ChatFlow 对齐 Dify：去掉可添加的「结束」节点；旧图 `end` 加载/发布时自动剥离（无回复出口时转为 `answer`）
- DAG 编排：正式问数与预览共用 `FlowRunner`；`llm_chat`/insight 只写变量池；最终 `answer` 必须经回答节点；图校验要求至少一个 answer；默认智能问数 rev 22 为 `answer_kb` / `answer_sql`
- 回答节点：`config.text` 与 `config.inputs.text` 互通；模板里 `null`/缺失变量按空串拼接，不抛错（预览与正式问答一致）
- 默认智能问数 DAG（rev 18）：本体澄清继续元数据，元数据出错再停；删除黑盒 `AskService.ask` / `builtin_ask` 节点（仅保留 migrator 升级旧图）
- 知识库 Milvus 字段扩展为 `dense_vector`（←question）/`sparse_vector`/`answer`（问答对）/`year`/`version`；MySQL `answer` 与之同构；智能问数与召回测试优先用这些字段
- Compose 拆成两套：`docker-compose.yml` 全家桶（含 Milvus + 网关/控制台），`docker-compose.deps.yml` 仅依赖供本机跑后端/前端
- 控制台「模型」可配置知识库嵌入（endpoint / model / key → `fed_ask_embed`），保存后热更新，不必只靠环境变量
- 鉴权始终开启（`FEDERATION_SECURITY_ENABLED=false` 已忽略）；无本地账号时控制台引导首次配置管理员（`/api/v1/auth/setup`）
- SQL 洞察与大模型对话合并：调色板不再新增 insight；`llm_chat` 勾选 sql 即走 InsightSession；默认智能问数末级改为 llm_chat；旧 insight 节点仍兼容
- DAG 画布：单击仅选中；双击或点「配置」再打开属性面板，避免一点就改参
- 默认 CORS 放行 `127.0.0.1:5173` / `:18080`（原先仅 localhost，本机 IP 访问会改删失败）
- 内置「智能问数」启动时若仍为单节点 `builtin_ask` 图，自动迁移并重新发布
- 知识向量：默认接本机 Milvus，且必须配置 HTTP 嵌入模型（禁止哈希回退/内存假命中）；`MILVUS_URI=` 才退回进程内索引供单测
- 问数补充提示词文案对齐 Hermes：`global`≈`MEMORY.md`，`personal`≈`USER.md`

### Added

- 问数自学习：好评→待审知识、`fed_ask_knowledge` + Milvus 问题向量、命中后模型判定短路；全局/个人补充提示词；建议去向落地（知识/提示词/本体）
- 打 `v*` 标签触发 GitHub Release（jar + CycloneDX SBOM）；`docs/RELEASING.md`
- `/api/v1/health` 附带问数嵌入 / pgvector 运维信号（无密钥）
- Playwright + axe 关键页面 WCAG 扫描；`docs/a11y-checklist.md` 人工 AT 清单
- `scripts/verify-all.sh` 一键对齐 CI 门禁
- 可选 pgvector ANN（`hnsw` / `ivfflat` / `none`，失败降级精确扫描）
- JDBC / file / both 术语嵌入持久化；DraftDialog 与数据源对话框焦点陷阱
- Playwright 冒烟与视觉基线（CI ubuntu-24.04）；Error Prone；CycloneDX SBOM
- HTTP/NIM + 哈希嵌入；ADR 0001；springdoc；Redis denylist；SpotBugs；版本/certify UI

### Changed

- 控制台升级 `vitest@5`（Node ≥ 22.12）；移除无用 `tinypool` override；保留 `minimatch@^11`
- CI frontend 增加 `npm audit --omit=dev`
- Dependabot 分组；生产 `npm audit --omit=dev` 目标 0
- 问数关键路径 ARIA（log / samples / composer / trace）
- 亮色主题 `--muted` 对比度达标；数据源状态点 `role=img` + `aria-label`
- 本体变更时清理术语向量内存缓存；无字面命中时嵌入 → n-gram

### Security

- `npm audit` 全量 0（vitest 5 清除原 `@vitest/mocker` moderate）
