package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.TableInfo;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAgentTools;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskInsightTool;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.InputParam;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.NodeSpec;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.OutputParam;

/**
 * 问数 DAG：Spring AI Alibaba {@link StateGraph} 执行，块模型对齐 Dify。
 * 每个块声明输入参数（selector / 常量）和输出参数；节点之间只通过变量池传递出参。
 *
 * <pre>
 * start → if_start
 *   ├─ resume ──────────────────────────────→ ontology_align
 *   └─ knowledge → if_knowledge
 *                    ├─ answered → answer
 *                    └─ continue → ontology_align
 * ontology_align → if_align
 *   ├─ clarify → clarify
 *   └─ continue → check_answerability → if_answerable
 *        ├─ clarify → clarify
 *        └─ continue → resolve_concept_tables → if_tables
 *             ├─ clarify → clarify
 *             └─ continue → tbox_sparql → sql_scope → if_scope
 *                  ├─ clarify → clarify
 *                  └─ continue → metadata → if_metadata
 *                       ├─ error → fail
 *                       └─ continue → insight → if_insight
 *                            ├─ error → fail
 *                            └─ answered → answer
 * </pre>
 */
public final class AskDag {

    static final String ROUTE = "route";

    private final AskAgentTools tools;
    private final AskInsightTool insightTool;
    private final double knowledgeThreshold;
    private final CompiledGraph graph;

    public AskDag(AskAgentTools tools, AskInsightTool insightTool, double knowledgeThreshold) {
        this.tools = tools;
        this.insightTool = insightTool;
        this.knowledgeThreshold = knowledgeThreshold;
        try {
            this.graph = compile();
        } catch (GraphStateException e) {
            throw new IllegalStateException("问数 DAG 编译失败", e);
        }
    }

    public void run(String question, Set<String> selectedEntities, AskRunRecorder recorder) {
        Session session = new Session(recorder);
        SESSION.set(session);
        try {
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("question", question);
            inputs.put("selectedEntities", List.copyOf(selectedEntities == null ? Set.of() : selectedEntities));
            graph.invoke(inputs);
        } finally {
            SESSION.remove();
        }
    }

    static List<NodeSpec> specs() {
        return List.of(
                spec("start", "start", "开始", null,
                        List.of(
                                InputParam.from("question", "string", "question"),
                                InputParam.from("selectedEntities", "array", "selectedEntities")),
                        List.of(out("question", "string"), out("selectedEntities", "array"), out("resume", "boolean"))),
                spec("if_start", "if-else", "是否消歧续跑", null,
                        List.of(InputParam.from("selectedEntities", "array", "sys", "selectedEntities")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("knowledge", "tool", "知识库", "search_knowledge",
                        List.of(
                                InputParam.from("query", "string", "sys", "question"),
                                InputParam.constant("topK", "number", AskKnowledgeService.DEFAULT_TOP_K)),
                        List.of(
                                out("hitCount", "number"), out("bestScore", "number"), out("shortCircuit", "boolean"),
                                out("hits", "array"), out("knowledgeId", "number"), out("answer", "string"),
                                out("sql", "string"), out("fewShotExamples", "array"), out("outcome", "string"))),
                spec("if_knowledge", "if-else", "知识是否短路", null,
                        List.of(InputParam.from("outcome", "string", "knowledge", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("ontology_align", "tool", "本体对齐", "align_business_context",
                        List.of(
                                InputParam.from("question", "string", "sys", "question"),
                                InputParam.from("selectedEntities", "array", "sys", "selectedEntities")),
                        List.of(
                                out("context", "object"), out("status", "string"), out("confidence", "number"),
                                out("concepts", "array"), out("seed", "string"), out("hits", "array"),
                                out("outcome", "string"))),
                spec("if_align", "if-else", "对齐是否继续", null,
                        List.of(InputParam.from("outcome", "string", "ontology_align", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("check_answerability", "tool", "可答性检查", "check_answerability",
                        List.of(InputParam.from("context", "object", "ontology_align", "context")),
                        List.of(
                                out("answerability", "object"), out("answerable", "boolean"), out("coverage", "number"),
                                out("suggestion", "string"), out("gaps", "array"), out("outcome", "string"))),
                spec("if_answerable", "if-else", "是否可答", null,
                        List.of(InputParam.from("outcome", "string", "check_answerability", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("resolve_concept_tables", "tool", "概念表映射", "resolve_concept_tables",
                        List.of(
                                InputParam.from("context", "object", "ontology_align", "context"),
                                InputParam.from("concepts", "array", "ontology_align", "concepts")),
                        List.of(
                                out("conceptTables", "object"), out("conceptTableDerivation", "array"),
                                out("howConceptTables", "string"), out("mappedCount", "number"), out("outcome", "string"))),
                spec("if_tables", "if-else", "是否有表映射", null,
                        List.of(InputParam.from("outcome", "string", "resolve_concept_tables", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("tbox_sparql", "tool", "TBox邻域SPARQL", "query_class_neighborhood",
                        List.of(
                                InputParam.from("className", "string", "ontology_align", "seed"),
                                InputParam.from("concepts", "array", "ontology_align", "concepts")),
                        List.of(
                                out("className", "string"), out("sparql", "string"), out("rows", "array"),
                                out("rowCount", "number"), out("relations", "array"), out("attributes", "array"),
                                out("outcome", "string"))),
                spec("sql_scope", "tool", "映射表抽取", "build_sql_scope",
                        List.of(
                                InputParam.from("context", "object", "ontology_align", "context"),
                                InputParam.from("conceptTables", "object", "resolve_concept_tables", "conceptTables")),
                        List.of(
                                out("scope", "object"), out("tables", "array"), out("largeTables", "object"),
                                out("tableCount", "number"), out("conceptTables", "object"), out("outcome", "string"))),
                spec("if_scope", "if-else", "表白名单是否可用", null,
                        List.of(InputParam.from("outcome", "string", "sql_scope", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("metadata", "tool", "元数据核对", "verify_ask_metadata",
                        List.of(
                                InputParam.from("context", "object", "ontology_align", "context"),
                                InputParam.from("tables", "array", "sql_scope", "tables")),
                        List.of(
                                out("report", "object"), out("tables", "array"), out("issues", "array"),
                                out("recovery", "boolean"), out("outcome", "string"))),
                spec("if_metadata", "if-else", "元数据是否继续", null,
                        List.of(InputParam.from("outcome", "string", "metadata", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("insight", "llm", "DataInsight", "ask_insight",
                        List.of(
                                InputParam.from("query", "string", "sys", "question"),
                                InputParam.from("context", "object", "ontology_align", "context"),
                                InputParam.from("scope", "object", "sql_scope", "scope"),
                                InputParam.from("metadata", "object", "metadata", "report"),
                                InputParam.from("conceptTables", "object", "resolve_concept_tables", "conceptTables"),
                                InputParam.from("fewShotExamples", "array", "knowledge", "fewShotExamples")),
                        List.of(
                                out("answer", "string"), out("partial", "boolean"), out("rowCount", "number"),
                                out("columns", "array"), out("concepts", "array"), out("outcome", "string"))),
                spec("if_insight", "if-else", "分析是否完成", null,
                        List.of(InputParam.from("outcome", "string", "insight", "outcome")),
                        List.of(out("matched", "boolean"), out("route", "string"))),
                spec("answer", "answer", "回答", null,
                        List.of(
                                InputParam.from("question", "string", "sys", "question"),
                                InputParam.from("knowledgeOutcome", "string", "knowledge", "outcome")),
                        List.of(out("text", "string"), out("fromKnowledge", "boolean"))),
                spec("clarify", "clarify", "澄清", null,
                        List.of(InputParam.from("question", "string", "sys", "question")),
                        List.of(out("message", "string"), out("candidates", "array"))),
                spec("fail", "fail", "失败", null,
                        List.of(InputParam.from("question", "string", "sys", "question")),
                        List.of(out("message", "string"))));
    }

    private CompiledGraph compile() throws GraphStateException {
        StateGraph graph = new StateGraph();
        for (NodeSpec spec : specs()) {
            graph.addNode(spec.id(), node_async(state -> execute(spec, state)));
        }
        graph.addEdge(StateGraph.START, "start")
                .addEdge("start", "if_start")
                .addConditionalEdges("if_start", edge_async(this::routeOf), Map.of(
                        "resume", "ontology_align",
                        "knowledge", "knowledge"))
                .addEdge("knowledge", "if_knowledge")
                .addConditionalEdges("if_knowledge", edge_async(this::routeOf), Map.of(
                        "answered", "answer",
                        "continue", "ontology_align"))
                .addEdge("ontology_align", "if_align")
                .addConditionalEdges("if_align", edge_async(this::routeOf), Map.of(
                        "clarify", "clarify",
                        "error", "fail",
                        "continue", "check_answerability"))
                .addEdge("check_answerability", "if_answerable")
                .addConditionalEdges("if_answerable", edge_async(this::routeOf), Map.of(
                        "clarify", "clarify",
                        "error", "fail",
                        "continue", "resolve_concept_tables"))
                .addEdge("resolve_concept_tables", "if_tables")
                .addConditionalEdges("if_tables", edge_async(this::routeOf), Map.of(
                        "clarify", "clarify",
                        "error", "fail",
                        "continue", "tbox_sparql"))
                .addEdge("tbox_sparql", "sql_scope")
                .addEdge("sql_scope", "if_scope")
                .addConditionalEdges("if_scope", edge_async(this::routeOf), Map.of(
                        "clarify", "clarify",
                        "error", "fail",
                        "continue", "metadata"))
                .addEdge("metadata", "if_metadata")
                .addConditionalEdges("if_metadata", edge_async(this::routeOf), Map.of(
                        "error", "fail",
                        "continue", "insight"))
                .addEdge("insight", "if_insight")
                .addConditionalEdges("if_insight", edge_async(this::routeOf), Map.of(
                        "error", "fail",
                        "answered", "answer",
                        "clarify", "clarify"))
                .addEdge("answer", StateGraph.END)
                .addEdge("clarify", StateGraph.END)
                .addEdge("fail", StateGraph.END);
        return graph.compile(CompileConfig.builder().saverConfig(SaverConfig.builder().build()).build());
    }

    private Map<String, Object> execute(NodeSpec spec, OverAllState state) {
        Session session = sessionOf(state);
        return switch (spec.id()) {
            case "start" -> runStart(spec, state, session);
            case "if_start", "if_knowledge", "if_align", "if_answerable", "if_tables", "if_scope", "if_metadata",
                    "if_insight" -> runIfElse(spec, state, session);
            case "knowledge" -> runKnowledge(spec, state, session);
            case "ontology_align" -> runAlign(spec, state, session);
            case "check_answerability" -> runAnswerability(spec, state, session);
            case "resolve_concept_tables" -> runConceptTables(spec, state, session);
            case "tbox_sparql" -> runTbox(spec, state, session);
            case "sql_scope" -> runSqlScope(spec, state, session);
            case "metadata" -> runMetadata(spec, state, session);
            case "insight" -> runInsight(spec, state, session);
            case "answer" -> runAnswer(spec, state, session);
            case "clarify" -> runClarify(spec, state, session);
            case "fail" -> runFail(spec, state, session);
            default -> throw new IllegalStateException("未知 DAG 节点: " + spec.id());
        };
    }

    private Map<String, Object> runStart(NodeSpec spec, OverAllState state, Session session) {
        return invokeBlock(spec, state, session, inputs -> {
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("question", inputs.get("question"));
            outputs.put("selectedEntities", inputs.get("selectedEntities"));
            boolean resume = inputs.get("selectedEntities") instanceof List<?> list && !list.isEmpty();
            outputs.put("resume", resume);
            outputs.put("outcome", resume ? "resume" : "knowledge");
            Map<String, Object> sys = new LinkedHashMap<>();
            sys.put("question", inputs.get("question"));
            sys.put("selectedEntities", inputs.get("selectedEntities"));
            Map<String, Object> patch = blockPatch(spec, outputs, resume ? "resume" : "knowledge");
            patch.put("sys", sys);
            return patch;
        }, true);
    }

    private Map<String, Object> runIfElse(NodeSpec spec, OverAllState state, Session session) {
        return invokeBlock(spec, state, session, inputs -> {
            String route = switch (spec.id()) {
                case "if_start" -> {
                    boolean resume = inputs.get("selectedEntities") instanceof List<?> list && !list.isEmpty();
                    yield resume ? "resume" : "knowledge";
                }
                case "if_knowledge" -> "answered".equals(inputs.get("outcome")) ? "answered" : "continue";
                case "if_insight" -> {
                    String outcome = String.valueOf(inputs.get("outcome"));
                    yield "error".equals(outcome) ? "error" : "answered";
                }
                default -> {
                    String outcome = String.valueOf(inputs.get("outcome"));
                    if ("clarify".equals(outcome) || "error".equals(outcome) || "continue".equals(outcome)
                            || "answered".equals(outcome)) {
                        yield outcome;
                    }
                    yield "continue";
                }
            };
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("matched", !"continue".equals(route) && !"knowledge".equals(route));
            outputs.put("route", route);
            outputs.put("outcome", route);
            return blockPatch(spec, outputs, route);
        }, false);
    }

    private Map<String, Object> runKnowledge(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("knowledge", "知识库：检索相似问答"));
        AtomicReference<AskAgentTools.KnowledgeResult> ref = new AtomicReference<>();
        Map<String, Object> patch = invokeBlock(spec, state, session, inputs -> {
            AskAgentTools.KnowledgeResult result = tools.executeKnowledge(
                    String.valueOf(inputs.get("query")),
                    asInt(inputs.get("topK"), AskKnowledgeService.DEFAULT_TOP_K),
                    knowledgeThreshold);
            ref.set(result);
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("hitCount", result.hits().size());
            outputs.put("bestScore", result.bestScore());
            outputs.put("shortCircuit", "answered".equals(result.outcome()));
            outputs.put("hits", result.hits());
            outputs.put("knowledgeId", result.knowledgeId());
            outputs.put("answer", result.answer());
            outputs.put("sql", result.sql());
            outputs.put("fewShotExamples", result.fewShotExamples() == null ? List.of() : result.fewShotExamples());
            outputs.put("outcome", result.outcome());
            session.knowledge = result;
            return blockPatch(spec, outputs, result.outcome());
        }, false);
        AskAgentTools.KnowledgeResult result = ref.get();
        if (result != null && !result.hits().isEmpty()) {
            session.recorder.emit("knowledge", Map.of("hits", result.hits(), "matches", result.hits()));
        }
        return patch;
    }

    private Map<String, Object> runAlign(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("ontology_align", "本体对齐：检索业务语义"));
        AtomicReference<BusinessContext> ref = new AtomicReference<>();
        Map<String, Object> patch = invokeBlock(spec, state, session, inputs -> {
            @SuppressWarnings("unchecked")
            List<String> selected = inputs.get("selectedEntities") instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of();
            BusinessContext context = tools.executeAlignBusinessContext(String.valueOf(inputs.get("question")), selected);
            ref.set(context);
            tools.bind(session.recorder, context);
            session.context = context;
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("context", context);
            outputs.put("status", context.status());
            outputs.put("confidence", context.confidence());
            outputs.put("concepts", context.concepts().stream().map(ConceptView::name).toList());
            outputs.put("seed", context.concepts().isEmpty() ? "" : context.concepts().get(0).name());
            outputs.put(
                    "hits",
                    context.matches().stream()
                            .map(hit -> Map.of(
                                    "name", hit.name(),
                                    "kind", hit.kind(),
                                    "labelZh", hit.labelZh() == null ? "" : hit.labelZh(),
                                    "matchedText", hit.matchedText() == null ? "" : hit.matchedText(),
                                    "score", hit.score()))
                            .toList());
            String outcome = OntologyTools.STATUS_NO_MATCH.equals(context.status())
                            || OntologyTools.STATUS_AMBIGUOUS.equals(context.status())
                            || context.concepts().isEmpty()
                    ? "clarify"
                    : "continue";
            outputs.put("outcome", outcome);
            return blockPatch(spec, outputs, outcome);
        }, false);
        BusinessContext context = ref.get();
        String outcome = String.valueOf(patch.get(ROUTE));
        if (context != null) {
            session.recorder.emit(
                    "align",
                    Map.of(
                            "status", context.status(),
                            "confidence", context.confidence(),
                            "hits", context.matches()));
            session.recorder.emit(
                    "ontology",
                    Map.of(
                            "mode",
                            "clarify".equals(outcome) ? "clarify" : "deterministic",
                            "context",
                            context));
        }
        return patch;
    }

    private Map<String, Object> runAnswerability(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("check_answerability", "可答性检查"));
        AtomicReference<AnswerabilityChecker.Answerability> ref = new AtomicReference<>();
        Map<String, Object> patch = invokeBlock(spec, state, session, inputs -> {
            BusinessContext context = (BusinessContext) inputs.get("context");
            AnswerabilityChecker.Answerability answerability = tools.executeCheckAnswerability(context);
            ref.set(answerability);
            session.answerability = answerability;
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("answerability", answerability);
            outputs.put("answerable", answerability.answerable());
            outputs.put("coverage", answerability.coverage());
            outputs.put("suggestion", answerability.suggestion());
            outputs.put("gaps", answerability.gaps());
            outputs.put("outcome", answerability.answerable() ? "continue" : "clarify");
            return blockPatch(spec, outputs, answerability.answerable() ? "continue" : "clarify");
        }, false);
        if (ref.get() != null) {
            session.recorder.emit("answerability", ref.get());
        }
        return patch;
    }

    private Map<String, Object> runConceptTables(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("resolve_concept_tables", "解析概念物理表映射"));
        return invokeBlock(spec, state, session, inputs -> {
            BusinessContext context = (BusinessContext) inputs.get("context");
            Map<String, Object> resolved = new LinkedHashMap<>(tools.executeResolveConceptTables(context));
            @SuppressWarnings("unchecked")
            Map<String, Object> tables = (Map<String, Object>) resolved.get("conceptTables");
            boolean anyMapped = tables != null
                    && tables.values().stream().anyMatch(v -> v != null && !String.valueOf(v).isBlank());
            resolved.put("outcome", anyMapped ? "continue" : "clarify");
            session.conceptTables = tables;
            return blockPatch(spec, resolved, anyMapped ? "continue" : "clarify");
        }, false);
    }

    private Map<String, Object> runTbox(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("tbox_sparql", "TBox 邻域 SPARQL"));
        Map<String, Object> patch = invokeBlock(spec, state, session, inputs -> {
            String seed = inputs.get("className") == null ? "" : String.valueOf(inputs.get("className"));
            Map<String, Object> outputs = new LinkedHashMap<>();
            if (seed.isBlank()) {
                outputs.put("rowCount", 0);
                outputs.put("rows", List.of());
                outputs.put("tool", "query_class_neighborhood");
                outputs.put("outcome", "continue");
                return blockPatch(spec, outputs, "continue");
            }
            try {
                Map<String, Object> result = tools.executeClassNeighborhood(seed);
                List<?> rows = (List<?>) result.get("rows");
                outputs.putAll(result);
                outputs.put("rows", rows == null ? List.of() : rows.stream().limit(30).toList());
                outputs.put("rowCount", rows == null ? 0 : rows.size());
                outputs.put("tool", "query_class_neighborhood");
                outputs.put("outcome", "continue");
                return blockPatch(spec, outputs, "continue");
            } catch (Exception e) {
                throw new IllegalStateException("本体邻域工具执行失败", e);
            }
        }, false);
        @SuppressWarnings("unchecked")
        Map<String, Object> outputs = (Map<String, Object>) patch.get("tbox_sparql");
        if (outputs != null) {
            session.recorder.emit("tbox", outputs);
        }
        return patch;
    }

    private Map<String, Object> runSqlScope(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("sql_scope", "抽取 SQL 表白名单"));
        return invokeBlock(spec, state, session, inputs -> {
            BusinessContext context = (BusinessContext) inputs.get("context");
            @SuppressWarnings("unchecked")
            Map<String, String> conceptTables = (Map<String, String>) inputs.get("conceptTables");
            SqlGuard.Scope scope = tools.executeBuildSqlScope(context, conceptTables);
            session.scope = scope;
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("scope", scope);
            outputs.put("tables", List.copyOf(scope.tables()));
            outputs.put("largeTables", scope.largeTables());
            outputs.put("tableCount", scope.tables().size());
            outputs.put("conceptTables", conceptTables == null ? Map.of() : conceptTables);
            String outcome = scope.tables().isEmpty() ? "clarify" : "continue";
            outputs.put("outcome", outcome);
            return blockPatch(spec, outputs, outcome);
        }, false);
    }

    private Map<String, Object> runMetadata(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("metadata", "元数据核对"));
        AtomicReference<MetadataReport> ref = new AtomicReference<>();
        Map<String, Object> patch = invokeBlock(spec, state, session, inputs -> {
            MetadataReport report = tools.executeVerifyAskMetadata((BusinessContext) inputs.get("context"));
            ref.set(report);
            session.metadata = report;
            boolean recovered = !report.recovered().isEmpty();
            Map<String, Object> outputs = metadataOutputs(report, recovered);
            outputs.put("report", report);
            String outcome = report.tables().isEmpty() ? "error" : "continue";
            outputs.put("outcome", outcome);
            return blockPatch(spec, outputs, outcome);
        }, false);
        MetadataReport report = ref.get();
        if (report != null) {
            session.recorder.emit(
                    "metadata",
                    Map.of("recovery", !report.recovered().isEmpty(), "report", report));
        }
        return patch;
    }

    private Map<String, Object> runInsight(NodeSpec spec, OverAllState state, Session session) {
        session.recorder.emit("stage", stage("insight", "DataInsight"));
        return invokeBlock(spec, state, session, inputs -> {
            String question = String.valueOf(inputs.get("query"));
            BusinessContext context = (BusinessContext) inputs.get("context");
            SqlGuard.Scope scope = (SqlGuard.Scope) inputs.get("scope");
            MetadataReport report = (MetadataReport) inputs.get("metadata");
            List<String> concepts = context.concepts().stream().map(ConceptView::name).toList();
            Map<String, Object> outputs = new LinkedHashMap<>();
            if (!insightTool.configured()) {
                String answer = "对齐状态=" + context.status() + "，种子类=" + concepts
                        + "，映射表=" + report.tables().size() + "。未配置大模型，已跳过 SQL。";
                outputs.put("partial", true);
                outputs.put("answer", answer);
                outputs.put("concepts", concepts);
                outputs.put("outcome", "answered");
                session.insightPartial = true;
                session.insightAnswer = answer;
                session.insightConcepts = concepts;
                return blockPatch(spec, outputs, "answered");
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fewShot = inputs.get("fewShotExamples") instanceof List<?> list
                    ? (List<Map<String, Object>>) list
                    : List.of();
            AskInsightTool.Result result =
                    insightTool.execute(question, context, scope, report, session.recorder.id(), tools, fewShot);
            session.insight = result;
            String answer = result.answer() == null || result.answer().isBlank()
                    ? "（模型未返回文本，请查看 sql/metadata 事件）"
                    : result.answer();
            session.insightAnswer = answer;
            outputs.put("answer", answer);
            outputs.put("tool", "run_readonly_sql");
            outputs.put("partial", false);
            if (result.query() != null) {
                outputs.put("rowCount", result.query().rows() == null ? 0 : result.query().rows().size());
                outputs.put(
                        "columns",
                        result.query().columns() == null
                                ? List.of()
                                : result.query().columns().stream().map(c -> c.name()).toList());
            }
            outputs.put("outcome", "answered");
            return blockPatch(spec, outputs, "answered");
        }, false);
    }

    private Map<String, Object> runAnswer(NodeSpec spec, OverAllState state, Session session) {
        return invokeBlock(spec, state, session, inputs -> {
            Map<String, Object> outputs = new LinkedHashMap<>();
            AskAgentTools.KnowledgeResult knowledge = session.knowledge;
            if (knowledge != null && "answered".equals(knowledge.outcome())) {
                Map<String, Object> answer = new LinkedHashMap<>();
                answer.put("text", knowledge.answer());
                answer.put("answer", knowledge.answer());
                answer.put("fromKnowledge", true);
                answer.put("knowledgeId", knowledge.knowledgeId());
                if (knowledge.sql() != null) {
                    answer.put("sql", knowledge.sql());
                }
                session.recorder.emit("answer", answer);
                outputs.put("text", knowledge.answer());
                outputs.put("fromKnowledge", true);
            } else {
                if (session.insightPartial) {
                    session.recorder.emit(
                            "clarify",
                            Map.of(
                                    "message",
                                    "已完成本体对齐与元数据核对；请在「模型」配置可用大模型以生成 SQL 并作答",
                                    "candidates",
                                    session.insightConcepts == null ? List.of() : session.insightConcepts));
                }
                String answerText = session.insightAnswer == null ? "" : session.insightAnswer;
                session.recorder.emit("agent", Map.of("thought", answerText));
                Map<String, Object> answer = new LinkedHashMap<>();
                answer.put("text", answerText);
                answer.put("answer", answerText);
                if (session.insightPartial) {
                    answer.put("partial", true);
                }
                if (session.insight != null && session.insight.query() != null) {
                    answer.put("rows", session.insight.query().rows());
                    answer.put("columns", session.insight.query().columns());
                    @SuppressWarnings("unchecked")
                    Map<String, Object> insightOut = (Map<String, Object>) DifyVariablePool.snapshot(state).get("insight");
                    if (insightOut != null) {
                        answer.put("rowCount", insightOut.get("rowCount"));
                    }
                }
                session.recorder.emit("answer", answer);
                outputs.put("text", answerText);
                outputs.put("fromKnowledge", false);
            }
            outputs.put("outcome", "answered");
            return blockPatch(spec, outputs, "answered");
        }, true);
    }

    private Map<String, Object> runClarify(NodeSpec spec, OverAllState state, Session session) {
        return invokeBlock(spec, state, session, inputs -> {
            Map<String, Object> payload = clarifyPayload(session);
            session.recorder.emit("clarify", payload);
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("message", payload.get("message"));
            outputs.put("candidates", payload.get("candidates"));
            outputs.put("outcome", "clarify");
            return blockPatch(spec, outputs, "clarify");
        }, true);
    }

    private Map<String, Object> runFail(NodeSpec spec, OverAllState state, Session session) {
        return invokeBlock(spec, state, session, inputs -> {
            String message = failMessage(session, state);
            session.recorder.emit("error", Map.of("message", message));
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("message", message);
            outputs.put("outcome", "error");
            return blockPatch(spec, outputs, "error");
        }, true);
    }

    private Map<String, Object> invokeBlock(
            NodeSpec spec,
            OverAllState state,
            Session session,
            Function<Map<String, Object>, Map<String, Object>> call,
            boolean lenient) {
        long started = System.currentTimeMillis();
        Map<String, Object> resolvedInputs;
        try {
            resolvedInputs = lenient ? resolveLenient(state, spec.inputs()) : DifyVariablePool.resolveInputs(state, spec.inputs());
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            emitStart(session, spec, spec.inputs(), Map.of());
            emitFinish(session, spec, Map.of(), Map.of("error", message), "error", 0, message);
            return Map.of(spec.id(), Map.of("error", message, "outcome", "error"), ROUTE, "error");
        }
        emitStart(session, spec, spec.inputs(), resolvedInputs);
        Map<String, Object> patch;
        try {
            patch = call.apply(resolvedInputs);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            emitFinish(session, spec, resolvedInputs, Map.of("error", message), "error",
                    Math.max(0, System.currentTimeMillis() - started), message);
            return Map.of(spec.id(), Map.of("error", message, "outcome", "error"), ROUTE, "error");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> outputs = (Map<String, Object>) patch.getOrDefault(spec.id(), Map.of());
        String outcome = String.valueOf(outputs.getOrDefault("outcome", patch.getOrDefault(ROUTE, "continue")));
        emitFinish(session, spec, resolvedInputs, outputs, outcome,
                Math.max(0, System.currentTimeMillis() - started), null);
        return patch;
    }

    private Map<String, Object> resolveLenient(OverAllState state, List<InputParam> params) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (InputParam param : params) {
            try {
                resolved.put(param.name(), DifyVariablePool.resolveInputs(state, List.of(param)).get(param.name()));
            } catch (RuntimeException e) {
                resolved.put(param.name(), param.value());
            }
        }
        return resolved;
    }

    private void emitStart(Session session, NodeSpec spec, List<InputParam> declared, Map<String, Object> resolved) {
        Map<String, Object> start = new LinkedHashMap<>();
        start.put("nodeId", spec.id());
        start.put("title", spec.title());
        start.put("type", spec.type());
        if (spec.tool() != null) {
            start.put("tool", spec.tool());
        }
        start.put("inputs", resolved);
        start.put("inputParams", DifyVariablePool.describeInputs(declared, resolved));
        session.recorder.emit("node_start", start);
    }

    private void emitFinish(
            Session session,
            NodeSpec spec,
            Map<String, Object> inputs,
            Map<String, Object> outputs,
            String outcome,
            long durationMs,
            String error) {
        Map<String, Object> finish = new LinkedHashMap<>();
        finish.put("nodeId", spec.id());
        finish.put("title", spec.title());
        finish.put("type", spec.type());
        if (spec.tool() != null) {
            finish.put("tool", spec.tool());
        }
        finish.put("outcome", outcome);
        finish.put("durationMs", durationMs);
        finish.put("inputs", inputs);
        finish.put("outputs", outputs);
        finish.put("inputParams", DifyVariablePool.describeInputs(spec.inputs(), inputs));
        finish.put("outputParams", DifyVariablePool.describeOutputs(spec.outputs(), outputs));
        if (error != null) {
            finish.put("error", error);
        }
        session.recorder.emit("node_finish", finish);
    }

    private Map<String, Object> blockPatch(NodeSpec spec, Map<String, Object> outputs, String route) {
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put(spec.id(), outputs);
        patch.put(ROUTE, route);
        return patch;
    }

    private String routeOf(OverAllState state) {
        return state.value(ROUTE, String.class).orElse("continue");
    }

    private Session sessionOf(OverAllState state) {
        Session session = SESSION.get();
        if (session == null) {
            throw new IllegalStateException("问数 DAG 缺少会话上下文");
        }
        return session;
    }

    private Map<String, Object> clarifyPayload(Session session) {
        BusinessContext context = session.context;
        if (session.answerability != null && !session.answerability.answerable()) {
            String message = session.answerability.suggestion() == null || session.answerability.suggestion().isBlank()
                    ? "本体覆盖不足，请换个说法或补充实体"
                    : session.answerability.suggestion();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("message", message);
            payload.put(
                    "candidates",
                    session.answerability.matchedTerms() == null ? List.of() : session.answerability.matchedTerms());
            payload.put("gaps", session.answerability.gaps() == null ? List.of() : session.answerability.gaps());
            return payload;
        }
        if (session.conceptTables != null
                && session.conceptTables.values().stream().noneMatch(v -> v != null && !String.valueOf(v).isBlank())) {
            List<String> concepts = context == null
                    ? List.of()
                    : context.concepts().stream().map(ConceptView::name).toList();
            return Map.of(
                    "message",
                    "命中概念没有表映射，无法执行 SQL。请先在本体中为相关类配置 catalog.schema.table。",
                    "candidates",
                    concepts);
        }
        if (session.scope != null && session.scope.tables().isEmpty()) {
            List<String> concepts = context == null
                    ? List.of()
                    : context.concepts().stream().map(ConceptView::name).toList();
            return Map.of(
                    "message",
                    "命中概念没有表映射，无法执行 SQL。请先在本体中为相关类配置 catalog.schema.table。",
                    "candidates",
                    concepts);
        }
        if (context == null) {
            return Map.of("message", "未能对齐到本体概念，请换个说法或补充实体", "candidates", List.of());
        }
        if (OntologyTools.STATUS_AMBIGUOUS.equals(context.status())) {
            return Map.of("message", "问题命中多个本体概念，请明确指哪一个", "candidates", context.matches());
        }
        if (context.concepts().isEmpty() || OntologyTools.STATUS_NO_MATCH.equals(context.status())) {
            return Map.of(
                    "message",
                    "没有在本体中找到问题涉及的业务对象，你想分析的是哪一类？",
                    "candidates",
                    tools.listConceptLabels(6));
        }
        return Map.of("message", "需要补充信息后才能继续问数", "candidates", List.of());
    }

    private String failMessage(Session session, OverAllState state) {
        if (session.metadata != null && session.metadata.tables().isEmpty()) {
            return "本体映射的表在元数据中都不存在：" + String.join("；", session.metadata.issues());
        }
        Object insight = DifyVariablePool.snapshot(state).get("insight");
        if (insight instanceof Map<?, ?> map && map.get("error") != null) {
            return String.valueOf(map.get("error"));
        }
        return "问数 DAG 执行失败";
    }

    private static Map<String, Object> metadataOutputs(MetadataReport report, boolean recovered) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("recovery", recovered);
        outputs.put("tableCount", report.tables().size());
        outputs.put("issueCount", report.issues().size());
        outputs.put("issues", report.issues());
        outputs.put("recovered", report.recovered());
        List<Map<String, Object>> tables = new ArrayList<>();
        for (TableInfo table : report.tables()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("table", table.table());
            row.put("concept", table.concept());
            row.put("timeColumn", table.timeColumn());
            row.put(
                    "mappedColumns",
                    table.mappedColumns().stream().map(c -> c.name()).toList());
            tables.add(row);
        }
        outputs.put("tables", tables);
        return outputs;
    }

    private static Map<String, Object> stage(String id, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("message", message);
        return payload;
    }

    private static NodeSpec spec(
            String id,
            String type,
            String title,
            String tool,
            List<InputParam> inputs,
            List<OutputParam> outputs) {
        return new NodeSpec(id, type, title, tool, inputs, outputs);
    }

    private static OutputParam out(String name, String type) {
        return new OutputParam(name, type);
    }

    private static int asInt(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return fallback;
    }

    private static final ThreadLocal<Session> SESSION = new ThreadLocal<>();

    static final class Session {
        final AskRunRecorder recorder;
        BusinessContext context;
        AnswerabilityChecker.Answerability answerability;
        Map<String, Object> conceptTables;
        SqlGuard.Scope scope;
        MetadataReport metadata;
        AskAgentTools.KnowledgeResult knowledge;
        AskInsightTool.Result insight;
        String insightAnswer;
        boolean insightPartial;
        List<String> insightConcepts;

        Session(AskRunRecorder recorder) {
            this.recorder = recorder;
        }
    }
}
