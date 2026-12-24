# 本体

OWL 本体是问数的语义元数据层。业务实例留在各数据源，经 Trino / 直连用 SQL 查询。存储是进程内 Jena TDB2（`data/tdb2`），产品形态对齐 Stardog Designer / Explorer / Voicebox，不引入商业 Stardog。

## 与 Stardog 的对应

| Stardog | 本仓库 |
| --- | --- |
| Designer：Class / Attribute / Relationship / Rules / Mapping | 控制台「本体」：全貌 / 类 / 属性 / 关系 / 公理；类上挂映射表 |
| Explorer：浏览、Query Builder、模型可视化 | 全貌画布 + List；P2 Query Builder |
| Studio：手写 SPARQL | P1 `POST /api/v1/ontology/sparql` |
| Voicebox：自然语言问图谱 | P3 `POST /api/v1/ontology/nl-query` 查 TBox；业务问数见 [ask.md](ask.md) |
| Virtual Graph：SPARQL 改写成 SQL | SPARQL 只查本体；业务数据走联邦 SQL |
| 查询时推理 | Jena 写入后推理，结果落命名图 `urn:fed:graph:inferred` |
| `voicebox.enabled` / 语义索引开关 | 术语向量默认必存，见 [ADR 0001](adr/0001-term-embedding.md) |

Stardog 官方入门：[Getting Started Series](https://docs.stardog.com/getting-started-series/)。

## 存什么

TDB2 保存：

- 类、`owl:DatatypeProperty`、`owl:ObjectProperty`
- 中英文 `rdfs:label`、别名、`rdfs:comment`
- domain / range、子类、传递、逆属性、函数属性、不相交
- 派生概念：`equivalentClass` + Restriction（过滤）以及可选 `sqlExpression`（度量）
- 码值个体，挂在属性枚举上
- 到物理 `catalog.schema.table` / 列的映射，以及 Join 路径

不保存业务数据实例。抽样行只在建模时给人看，不入库。

快照中的类、`owl:DatatypeProperty`、`owl:ObjectProperty` 带完整 IRI。名字取 base 之后的整段；domain / range / inverse 引用完整 IRI。`OntologyIndex` 按完整 IRI 建索引，按名字查找遇到重名时返回全部候选。手工元素继续用原名字接口；`requireName` 只用于手工新建。

## R2RML 与 TBox

从已采集元数据生成直接映射（对应 Stardog `MappingGenerator`），或上传 / 粘贴 R2RML（对应 `virtual add`）。用 Jena 读取后再薄解析 `TriplesMap`、逻辑表、subject map、predicate-object map 和引用映射。

直接映射 IRI（catalog、schema、表名、列名分别百分号编码）：

| 元素 | IRI |
| --- | --- |
| `owl:Class` | `{base}{catalog}/{schema}/{table}` |
| `owl:DatatypeProperty` | `{base}{catalog}/{schema}/{table}#{column}` |
| `owl:ObjectProperty` | `{base}{catalog}/{schema}/{table}#ref-{外键列}` |

`base` 默认 `https://cmdevops.cmcc.com/ontology/soc#`，可用 `federation.r2rml.base-iri` 修改。这类 IRI 在 `#` 之后含 `/`，Turtle 中写成完整 `<...>`。

按 Stardog `VirtualGraphDataModelGenerator`：常量 `rdf:type` 对象声明为 `owl:Class`。`rr:class` 与 predicate-object map 里谓词为 `rdf:type`、对象为常量类 IRI 的写法等价；同一 IRI 只声明一次，两个不同 IRI 则都保留为类。`rdf:type` 不会变成数据属性或对象属性。常量谓词即属性 IRI；字面对象为 `owl:DatatypeProperty`；`rr:IRI` 对象为 `owl:ObjectProperty`。不写 ABox。上传的 R2RML 按其自身 IRI 推 TBox。

直接映射按 W3C Direct Mapping：每一列（含外键列）都生成 `owl:DatatypeProperty` 并投影 `fed:mappedColumn`；外键在父表位于本次映射范围内时另外生成 `owl:ObjectProperty` `#ref-{外键列}`。

映射投影为 `fed:mappedTable`、`fed:mappedColumn`、`fed:joinFromColumn`、`fed:joinToColumn`。R2RML 原文不保存。冲突策略 `skip` / `overwrite` / `fail`，默认 `federation.r2rml.on-conflict=skip`。

写入 TDB2 后同步向量化到 Milvus `ontology_terms`（COSINE），文本沿用 lexicon，记录带完整 IRI。问数仍读现有 JDBC / 文件向量。

关系型到 OWL：

| 关系型 | OWL |
| --- | --- |
| 表 | Class |
| 每一列（含外键列） | DatatypeProperty + xsd 类型 |
| 外键 | 另加 ObjectProperty |
| 枚举码值 | NamedIndividual |
| 父子层级 | `rdfs:subClassOf`；传递关系用 `TransitiveProperty` |

金额用 `xsd:decimal`。Voicebox 对齐要求：label / comment 写清楚；属性挂接优先 `schema:domainIncludes` / `rangeIncludes`。

## 推理

Jena 规则推理覆盖子类、传递、逆属性、domain / range。`level >= 3` 这类数值区间等价类在编译 SQL 时写成 WHERE，不交给规则推理器。不用 Openllet。

断言三元组在默认图，推理结果在 `urn:fed:graph:inferred`。每次写入在同一事务里重算推理图。带推理的查询读默认图加推理图。也可 `POST /api/v1/ontology/reason` 手动重算。

## 控制台与 API

侧栏「本体」：全貌、类、属性、关系、公理。码值在属性枚举里编辑。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/ontology` | 全貌 Snapshot |
| POST | `/api/v1/ontology/sparql` | P1 手写 SPARQL SELECT |
| POST | `/api/v1/ontology/query-builder` | P2 按类拼 SPARQL |
| POST | `/api/v1/ontology/nl-query` | P3 Voicebox：抽概念 → 链接 IRI → 只查 TBox 的 SPARQL |
| GET | `/api/v1/ontology/health` | 映射缺口、未审定、孤儿实体等 |
| GET | `/api/v1/ontology/turtle` | Turtle 导出 |
| PUT | `/api/v1/ontology/concepts/{name}` 等 | 类 / 属性 / 关系 / 码值 / 派生概念 |
| PUT | `/api/v1/ontology/concepts\|attributes\|relations/by-iri` | 按完整 IRI 编辑（IRI 放请求体） |
| DELETE | `/api/v1/ontology/entities/by-iri?iri=...` | 按完整 IRI 删除（IRI 百分号编码） |
| PUT | `/api/v1/ontology/{name}/certified` | 审定 |
| GET/POST | `/api/v1/ontology/versions` | 快照、回滚、diff |
| POST | `/api/v1/ontology/r2rml/generate` | 从已采集元数据生成直接映射并推 TBox |
| POST | `/api/v1/ontology/r2rml/import` | 上传或粘贴 R2RML 并推 TBox |
| POST | `/api/v1/ontology/embeddings/rebuild-milvus` | 重建 Milvus `ontology_terms` |

`nl-query` 入参不变。流程：LLM 抽出概念短语 → 字面匹配并用 Milvus `ontology_terms` 链接 IRI → 把 IRI、label、comment 和邻域交给 LLM 生成只查 TBox 的 SELECT → `OntologySparqlGuard` 校验后在 TDB2 执行（默认带推理）→ 直接返回 SPARQL 和结果，并带 `concepts`、`linkedIris`。不使用 few-shot，不做 LLM 总结。LLM 未配置、调用失败或无法解析 SELECT 时返回错误；抽不出概念或链接不到 IRI 时返回空结果表并带警告。

三条查本体的路径默认可以带推理。问业务数据仍走 SQL。

问数主路径：

```text
问题
 → 概念对齐（字面 label/alias + 必存术语向量）
 → SPARQL 扩 TBox 邻域
 → BusinessContext（只带已映射元素）
 → 联邦 SQL
```

没有表映射的概念不进 SQL，覆盖不足则澄清。

## 治理

- 审定（`certified`）：问数优先已审定口径。
- 版本：`data/ontology-versions`；可回滚、可对比。
- 健康检查：缺表 / 缺列、大表无时间列、孤儿属性、断关系、未审定派生。

控制台本体页可从元数据选表生成、导入 R2RML，并显示结果 diff。

## 尚未做

- 按用例描述生成类 / 关系 / 属性（Stardog Voicebox for Designer）
- 起草提案门禁：草稿先 pending，确认后再写入

历史设计里的「勾表起草 → 三智能体工具循环」已拆除，不再作为主路径。
