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

关系型到 OWL：

| 关系型 | OWL |
| --- | --- |
| 表 | Class |
| 非外键列 | DatatypeProperty + xsd 类型 |
| 外键 | ObjectProperty |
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
| POST | `/api/v1/ontology/nl-query` | P3 自然语言 → 受限 SPARQL |
| GET | `/api/v1/ontology/health` | 映射缺口、未审定、孤儿实体等 |
| GET | `/api/v1/ontology/turtle` | Turtle 导出 |
| PUT | `/api/v1/ontology/concepts/{name}` 等 | 类 / 属性 / 关系 / 码值 / 派生概念 |
| PUT | `/api/v1/ontology/{name}/certified` | 审定 |
| GET/POST | `/api/v1/ontology/versions` | 快照、回滚、diff |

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

## 尚未做

- 按用例描述生成类 / 关系 / 属性（Stardog Voicebox for Designer）
- Turtle / OWL 导入（现在只导出）
- 起草提案门禁：草稿先 pending，确认后再写入

历史设计里的「勾表起草 → 三智能体工具循环」已拆除，不再作为主路径。
