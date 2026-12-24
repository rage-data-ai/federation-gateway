# 问数

`POST /api/v1/ask` 由 `AskRuntime` 启动 Spring AI Alibaba `StateGraph`。图是固定的 Dify 风格 DAG：每个块声明输入参数和输出参数，下游用 selector 取上游出参。DataInsight 块内仍用 AgentScope `ReActAgent` 调 `run_readonly_sql`。

本体对齐与 TBox 见 [ontology.md](ontology.md)。

## DAG

```text
start → if_start
  ├─ resume（已选实体）──────────────────→ ontology_align
  └─ knowledge → if_knowledge
                   ├─ answered → answer
                   └─ continue → ontology_align
ontology_align → if_align
  ├─ clarify → clarify
  └─ continue → check_answerability → if_answerable
       ├─ clarify → clarify
       └─ continue → resolve_concept_tables → if_tables
            ├─ clarify → clarify
            └─ continue → tbox_sparql → sql_scope → if_scope
                 ├─ clarify → clarify
                 └─ continue → metadata → if_metadata
                      ├─ error → fail
                      └─ continue → insight → if_insight
                           ├─ error → fail
                           └─ answered → answer
```

变量池：`sys.question`、`sys.selectedEntities`，以及各块 id 下的出参，例如 `ontology_align.seed`、`sql_scope.tables`。

## SSE

首个事件 `run` 带 `runId`、`conversationId`、`orchestrator: spring_ai_alibaba`。过程事件包括 `stage`、`node_start`、`node_finish`（含 `inputParams` / `outputParams`）、`align`、`ontology`、`tbox`、`metadata`、`knowledge`。结束为 `answer`、`clarify` 或 `error`。

`POST /api/v1/ask/answerable` 仍走 `AskRuntime.answerability`。

## 护栏

- 只执行 `SqlGuard.inspect` 通过的只读 SQL，表必须在当前映射白名单内。
- 大表必须带时间列范围。
- 无表映射不跑 SQL，改为澄清。
- 未配置大模型时，DAG 仍跑完对齐与元数据，回答为 partial，并提示去配置模型。

## 附属能力

问数页内 Tab：对话、建议、提示词、知识。侧栏不单独做知识库或应用广场。

- 知识：高分命中可短路作答；好评进入待审知识。问题向量在 Milvus 集合 `ask_knowledge`（含 `sql` 字段）。若已有集合缺少 `sql`，删除后按新 schema 重建，再从知识正本重写已审核条目。未短路时 `knowledge` 输出相似度最高的 N 条「问题 + 完整 SQL」（默认 3，`federation.ask.few-shot-top-k`），`insight` 写入生成 SQL 的提示词。澄清后续跑跳过 `knowledge`，因此没有 few-shot。短路规则、DAG 节点和顺序不变。
- 提示词：全局 ≈ Hermes `MEMORY.md`，个人 ≈ `USER.md`。
- 记录：`fed_ask_run`；历史按登录用户隔离。

模型客户端走 AgentScope（`dashscope` / OpenAI 兼容 / Anthropic 兼容）。仓库不依赖 LangChain4j，也不再提供可拖拽 ChatFlow / 应用发布。
