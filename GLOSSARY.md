# 联邦问数

跨源联邦查询网关上的对话式问数（Spring AI Alibaba DAG 编排）。

## Language

**AskRuntime（问数运行时）**:
问数门面：启动 Spring AI Alibaba `StateGraph`，按 Dify 风格块执行知识检索、本体对齐、TBox、元数据与 DataInsight；每块有输入/输出参数。
_Avoid_: ChatFlow, AskService（已拆除）, pipeline

**Ask DAG（问数图）**:
固定工作流。块类型含 start / tool / if-else / llm / answer / clarify / fail；变量池用 selector（如 `sys.question`、`ontology_align.seed`）传递出参。
_Avoid_: ChatFlow 画布, 自由拖拽 DAG

**AgentScope**:
阿里 AgentScope Java；DataInsight 块内用 `ReActAgent` 调用 `run_readonly_sql`。模型客户端仍走 AgentScope。
_Avoid_: Tinyflow, LangChain4j（已移除，模型客户端一律 AgentScope）

**nl-query**:
`POST /api/v1/ontology/nl-query`。Voicebox 式只查 OWL TBox，返回 SPARQL 与结果，不做总结。

**few-shot（问数示例）**:
已审核知识中的「问题 + 完整 SQL」，供 insight 生成 SQL 时参考。不写入本体。

**Align（对齐）**:
把自然语言问题命中到本体类/属性/关系（含必存术语向量）。
_Avoid_: retrieve-only, RAG-only

**TBox 邻域**:
以种子类为中心的 SPARQL 扩邻域（层级/关系/属性）。

**Run（问数回合）**:
一次用户提问及其流水线结果；可归入 Conversation。

**Conversation（对话）**:
同一用户的多轮问数序列，用 conversationId 串联。

**本体（Ontology）**:
OWL TBox：类 / 数据属性 / 对象属性 / 公理；控制台与 SPARQL P1/P2/P3 路径。

**R2RML**:
把关系表映射到 RDF 的 W3C 映射语言。本仓库用直接映射或上传文件推出 TBox，原文不保存。

**直接映射（Direct Mapping）**:
由已采集元数据生成的 R2RML，对应 Stardog `MappingGenerator`。

**数据源（Catalog）**:
联邦可查询的外部库连接配置。
