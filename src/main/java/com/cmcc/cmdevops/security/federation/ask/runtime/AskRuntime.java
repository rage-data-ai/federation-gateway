package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.TableInfo;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import tools.jackson.databind.ObjectMapper;

/**
 * 问数编排：DAG 节点只保留入参 / 出参 / outcome；具体处理全部是显式工具步骤。
 *
 * <pre>
 * knowledge                tool=search_knowledge
 *   → ontology_align       tool=align_business_context
 *   → check_answerability  tool=check_answerability
 *   → resolve_concept_tables tool=resolve_concept_tables   ← Concept.table 查找
 *   → tbox_sparql          tool=query_class_neighborhood
 *   → sql_scope            tool=build_sql_scope
 *   → metadata             tool=verify_ask_metadata
 *   → insight              tool=ask_insight (内部仅 run_readonly_sql)
 * </pre>
 */
@Service
public class AskRuntime {

    private static final Logger log = LoggerFactory.getLogger(AskRuntime.class);
    private static final double DEFAULT_KNOWLEDGE_SHORT_CIRCUIT = 0.92;

    private final AskAgentTools tools;
    private final AskInsightTool insightTool;
    private final AskFeedbackStore feedbackStore;

    public AskRuntime(
            OntologyTools ontologyTools,
            OntologyQueryService ontologyQuery,
            QueryService queryService,
            AgentScopeModelFactory models,
            FederationProperties properties,
            ObjectMapper mapper,
            AskFeedbackStore feedbackStore,
            MetadataStore metadataStore,
            MetadataVerifier verifier,
            AskKnowledgeService knowledge,
            AskPromptService prompts) {
        this(ontologyTools, ontologyQuery, queryService, models, properties, mapper, feedbackStore,
                metadataStore, verifier, knowledge, prompts, new AskInsightTool(models, prompts));
    }

    @Autowired
    public AskRuntime(
            OntologyTools ontologyTools,
            OntologyQueryService ontologyQuery,
            QueryService queryService,
            AgentScopeModelFactory models,
            FederationProperties properties,
            ObjectMapper mapper,
            AskFeedbackStore feedbackStore,
            MetadataStore metadataStore,
            MetadataVerifier verifier,
            AskKnowledgeService knowledge,
            AskPromptService prompts,
            AskInsightTool insightTool) {
        this.feedbackStore = feedbackStore;
        this.insightTool = insightTool;
        OntologyEntityViews views = new OntologyEntityViews(ontologyQuery);
        this.tools = new AskAgentTools(
                ontologyTools,
                views,
                ontologyQuery,
                queryService,
                mapper,
                metadataStore,
                verifier,
                properties.getAsk().getMinConfidence(),
                knowledge,
                prompts);
    }

    public AnswerabilityChecker.Answerability answerability(String question) {
        return tools.executeAnswerability(question);
    }

    public void ask(AskRequest request, AskListener listener) {
        if (request == null || request.question() == null || request.question().isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        AskRunRecorder recorder = new AskRunRecorder(
                request, GatewayUser.current().name(), listener, System.currentTimeMillis());
        try {
            Set<String> selected = request.selectedEntities() == null
                    ? Set.of()
                    : new java.util.LinkedHashSet<>(request.selectedEntities());
            runAsk(request.question().strip(), selected, recorder);
        } catch (RuntimeException e) {
            recorder.failed(e);
            recorder.emit("error", Map.of("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            saveRun(recorder);
        }
    }

    /** 编排：只串联工具节点并按 outcome 路由。 */
    private void runAsk(String question, Set<String> selectedEntities, AskRunRecorder recorder) {
        AskFlowNode.Execution flow = new AskFlowNode.Execution(Map.of(
                "question", question,
                "selectedEntities", List.copyOf(selectedEntities == null ? Set.of() : selectedEntities)));
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("runId", recorder.id());
        run.put("conversationId", recorder.conversationId());
        run.put("orchestrator", "builtin_ask_dag");
        if (selectedEntities != null && !selectedEntities.isEmpty()) {
            run.put("selectedEntities", List.copyOf(selectedEntities));
            run.put("resumeFrom", "ontology_align");
        }
        recorder.emit("run", run);

        if ((selectedEntities == null || selectedEntities.isEmpty()) && runKnowledge(flow, recorder)) {
            return;
        }
        if (!runOntologyAlign(flow, recorder)) {
            return;
        }
        if (!runCheckAnswerability(flow, recorder)) {
            return;
        }
        if (!runResolveConceptTables(flow, recorder)) {
            return;
        }
        runTboxSparql(flow, recorder);
        if (!runSqlScope(flow, recorder)) {
            return;
        }
        if (!runMetadata(flow, recorder)) {
            return;
        }
        runInsight(flow, recorder);
    }

    /** tool=search_knowledge */
    private boolean runKnowledge(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("knowledge", "知识库：检索相似问答"));
        AtomicReference<AskAgentTools.KnowledgeResult> ref = new AtomicReference<>();
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "knowledge",
                "知识库",
                "search_knowledge",
                Map.of("query", "{{#sys.question#}}", "topK", AskKnowledgeService.DEFAULT_TOP_K),
                inputs -> {
                    AskAgentTools.KnowledgeResult result = tools.executeKnowledge(
                            (String) inputs.get("query"),
                            (Integer) inputs.get("topK"),
                            DEFAULT_KNOWLEDGE_SHORT_CIRCUIT);
                    ref.set(result);
                    Map<String, Object> outputs = new LinkedHashMap<>();
                    outputs.put("hitCount", result.hits().size());
                    outputs.put("bestScore", result.bestScore());
                    outputs.put("shortCircuit", "answered".equals(result.outcome()));
                    outputs.put("hits", result.hits());
                    if (result.knowledgeId() != null) {
                        outputs.put("knowledgeId", result.knowledgeId());
                    }
                    if (result.answer() != null) {
                        outputs.put("answer", result.answer());
                    }
                    return new AskFlowNode.Result(outputs, result.outcome(), null);
                });
        AskAgentTools.KnowledgeResult result = ref.get();
        if (result != null && !result.hits().isEmpty()) {
            recorder.emit("knowledge", Map.of("hits", result.hits(), "matches", result.hits()));
        }
        if (!"answered".equals(node.outcome()) || result == null) {
            return false;
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("text", result.answer());
        answer.put("answer", result.answer());
        answer.put("fromKnowledge", true);
        answer.put("knowledgeId", result.knowledgeId());
        if (result.sql() != null) {
            answer.put("sql", result.sql());
        }
        recorder.emit("answer", answer);
        return true;
    }

    /** tool=align_business_context — 只做对齐，不查表、不做可答性。 */
    private boolean runOntologyAlign(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("ontology_align", "本体对齐：检索业务语义"));
        AtomicReference<BusinessContext> ref = new AtomicReference<>();
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "ontology_align",
                "本体对齐",
                "align_business_context",
                Map.of(
                        "question", "{{#sys.question#}}",
                        "selectedEntities", "{{#sys.selectedEntities#}}"),
                inputs -> {
                    @SuppressWarnings("unchecked")
                    List<String> selected = (List<String>) inputs.get("selectedEntities");
                    BusinessContext context = tools.executeAlignBusinessContext(
                            (String) inputs.get("question"), selected);
                    ref.set(context);
                    tools.bind(recorder, context);
                    Map<String, Object> outputs = new LinkedHashMap<>();
                    outputs.put("context", context);
                    outputs.put("status", context.status());
                    outputs.put("confidence", context.confidence());
                    outputs.put(
                            "concepts",
                            context.concepts().stream().map(ConceptView::name).toList());
                    outputs.put(
                            "seed",
                            context.concepts().isEmpty() ? "" : context.concepts().get(0).name());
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
                    return new AskFlowNode.Result(outputs, outcome, null);
                });
        BusinessContext context = ref.get();
        if (context != null) {
            recorder.emit(
                    "align",
                    Map.of(
                            "status", context.status(),
                            "confidence", context.confidence(),
                            "hits", context.matches()));
            recorder.emit(
                    "ontology",
                    Map.of(
                            "mode",
                            "clarify".equals(node.outcome()) ? "clarify" : "deterministic",
                            "context",
                            context));
        }
        if ("clarify".equals(node.outcome())) {
            emitOntologyClarify(recorder, context);
            return false;
        }
        if ("error".equals(node.outcome()) || context == null) {
            recorder.emit("error", Map.of("message", node.error() == null ? "本体对齐失败" : node.error()));
            return false;
        }
        return true;
    }

    /** tool=check_answerability — 独立可答性工具。 */
    private boolean runCheckAnswerability(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("check_answerability", "可答性检查"));
        AtomicReference<AnswerabilityChecker.Answerability> ref = new AtomicReference<>();
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "check_answerability",
                "可答性检查",
                "check_answerability",
                Map.of("context", "{{#ontology_align.context#}}"),
                inputs -> {
                    BusinessContext context = (BusinessContext) inputs.get("context");
                    AnswerabilityChecker.Answerability answerability = tools.executeCheckAnswerability(context);
                    ref.set(answerability);
                    Map<String, Object> outputs = new LinkedHashMap<>();
                    outputs.put("answerability", answerability);
                    outputs.put("answerable", answerability.answerable());
                    outputs.put("coverage", answerability.coverage());
                    outputs.put("suggestion", answerability.suggestion());
                    outputs.put("gaps", answerability.gaps());
                    return new AskFlowNode.Result(
                            outputs, answerability.answerable() ? "continue" : "clarify", null);
                });
        AnswerabilityChecker.Answerability answerability = ref.get();
        if (answerability != null) {
            recorder.emit("answerability", answerability);
        }
        if ("clarify".equals(node.outcome())) {
            String message = answerability == null || answerability.suggestion() == null || answerability.suggestion().isBlank()
                    ? "本体覆盖不足，请换个说法或补充实体"
                    : answerability.suggestion();
            List<?> candidates = answerability == null || answerability.matchedTerms() == null
                    ? List.of()
                    : answerability.matchedTerms();
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            message,
                            "candidates",
                            candidates,
                            "gaps",
                            answerability == null || answerability.gaps() == null
                                    ? List.of()
                                    : answerability.gaps()));
            return false;
        }
        return !"error".equals(node.outcome());
    }

    /**
     * tool=resolve_concept_tables — 从对齐概念读本体预置 Concept.table。
     * 这是用户看不到的“入参怎么变成 conceptTables”的显式步骤。
     */
    private boolean runResolveConceptTables(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("resolve_concept_tables", "解析概念物理表映射"));
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "resolve_concept_tables",
                "概念表映射",
                "resolve_concept_tables",
                Map.of(
                        "context", "{{#ontology_align.context#}}",
                        "concepts", "{{#ontology_align.concepts#}}"),
                inputs -> {
                    BusinessContext context = (BusinessContext) inputs.get("context");
                    Map<String, Object> resolved = tools.executeResolveConceptTables(context);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> tables = (Map<String, Object>) resolved.get("conceptTables");
                    boolean anyMapped = tables != null
                            && tables.values().stream().anyMatch(v -> v != null && !String.valueOf(v).isBlank());
                    return new AskFlowNode.Result(resolved, anyMapped ? "continue" : "clarify", null);
                });
        if ("clarify".equals(node.outcome())) {
            @SuppressWarnings("unchecked")
            List<String> concepts = (List<String>) flow.resolve("{{#ontology_align.concepts#}}");
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "命中概念没有表映射，无法执行 SQL。请先在本体中为相关类配置 catalog.schema.table。",
                            "candidates",
                            concepts == null ? List.of() : concepts));
            return false;
        }
        return !"error".equals(node.outcome());
    }

    /** tool=query_class_neighborhood */
    private void runTboxSparql(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("tbox_sparql", "TBox 邻域 SPARQL"));
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "tbox_sparql",
                "TBox邻域SPARQL",
                "query_class_neighborhood",
                Map.of(
                        "className", "{{#ontology_align.seed#}}",
                        "concepts", "{{#ontology_align.concepts#}}"),
                inputs -> {
                    String seed = (String) inputs.get("className");
                    try {
                        if (seed == null || seed.isBlank()) {
                            return new AskFlowNode.Result(
                                    Map.of("rowCount", 0, "rows", List.of(), "tool", "query_class_neighborhood"),
                                    "continue",
                                    null);
                        }
                        Map<String, Object> result = tools.executeClassNeighborhood(seed);
                        List<?> rows = (List<?>) result.get("rows");
                        Map<String, Object> outputs = new LinkedHashMap<>(result);
                        outputs.put("rows", rows == null ? List.of() : rows.stream().limit(30).toList());
                        outputs.put("rowCount", rows == null ? 0 : rows.size());
                        outputs.put("tool", "query_class_neighborhood");
                        return new AskFlowNode.Result(outputs, "continue", null);
                    } catch (Exception e) {
                        throw new IllegalStateException("本体邻域工具执行失败", e);
                    }
                });
        recorder.emit("tbox", node.outputs());
    }

    /** tool=build_sql_scope — 入参来自 resolve_concept_tables + ontology_align。 */
    private boolean runSqlScope(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("sql_scope", "抽取 SQL 表白名单"));
        AtomicReference<SqlGuard.Scope> ref = new AtomicReference<>();
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "sql_scope",
                "映射表抽取",
                "build_sql_scope",
                Map.of(
                        "context", "{{#ontology_align.context#}}",
                        "conceptTables", "{{#resolve_concept_tables.conceptTables#}}"),
                inputs -> {
                    BusinessContext context = (BusinessContext) inputs.get("context");
                    @SuppressWarnings("unchecked")
                    Map<String, String> conceptTables = (Map<String, String>) inputs.get("conceptTables");
                    SqlGuard.Scope scope = tools.executeBuildSqlScope(context, conceptTables);
                    ref.set(scope);
                    Map<String, Object> outputs = new LinkedHashMap<>();
                    outputs.put("scope", scope);
                    outputs.put("tables", List.copyOf(scope.tables()));
                    outputs.put("largeTables", scope.largeTables());
                    outputs.put("tableCount", scope.tables().size());
                    outputs.put("conceptTables", conceptTables == null ? Map.of() : conceptTables);
                    return new AskFlowNode.Result(
                            outputs, scope.tables().isEmpty() ? "clarify" : "continue", null);
                });
        if ("clarify".equals(node.outcome())) {
            @SuppressWarnings("unchecked")
            List<String> concepts = (List<String>) flow.resolve("{{#ontology_align.concepts#}}");
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "命中概念没有表映射，无法执行 SQL。请先在本体中为相关类配置 catalog.schema.table。",
                            "candidates",
                            concepts == null ? List.of() : concepts));
            return false;
        }
        return ref.get() != null && !"error".equals(node.outcome());
    }

    /** tool=verify_ask_metadata */
    private boolean runMetadata(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("metadata", "元数据核对"));
        AtomicReference<MetadataReport> ref = new AtomicReference<>();
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "metadata",
                "元数据核对",
                "verify_ask_metadata",
                Map.of(
                        "context", "{{#ontology_align.context#}}",
                        "tables", "{{#sql_scope.tables#}}"),
                inputs -> {
                    MetadataReport report = tools.executeVerifyAskMetadata((BusinessContext) inputs.get("context"));
                    ref.set(report);
                    boolean recovered = !report.recovered().isEmpty();
                    Map<String, Object> outputs = metadataOutputs(report, recovered);
                    outputs.put("report", report);
                    return new AskFlowNode.Result(
                            outputs, report.tables().isEmpty() ? "error" : "continue", null);
                });
        MetadataReport report = ref.get();
        if (report != null) {
            recorder.emit(
                    "metadata",
                    Map.of("recovery", !report.recovered().isEmpty(), "report", report));
        }
        if ("error".equals(node.outcome()) || report == null || report.tables().isEmpty()) {
            String message = report == null
                    ? (node.error() == null ? "元数据工具失败" : node.error())
                    : "本体映射的表在元数据中都不存在：" + String.join("；", report.issues());
            recorder.emit("error", Map.of("message", message));
            return false;
        }
        return true;
    }

    /** tool=ask_insight */
    private void runInsight(AskFlowNode.Execution flow, AskRunRecorder recorder) {
        recorder.emit("stage", stage("insight", "DataInsight"));
        AtomicReference<AskInsightTool.Result> ref = new AtomicReference<>();
        AskFlowNode.Result node = AskFlowNode.invoke(
                flow,
                recorder,
                "insight",
                "DataInsight",
                "ask_insight",
                Map.of(
                        "query", "{{#sys.question#}}",
                        "context", "{{#ontology_align.context#}}",
                        "scope", "{{#sql_scope.scope#}}",
                        "metadata", "{{#metadata.report#}}",
                        "conceptTables", "{{#resolve_concept_tables.conceptTables#}}"),
                inputs -> {
                    String question = (String) inputs.get("query");
                    BusinessContext context = (BusinessContext) inputs.get("context");
                    SqlGuard.Scope scope = (SqlGuard.Scope) inputs.get("scope");
                    MetadataReport report = (MetadataReport) inputs.get("metadata");
                    List<String> concepts = context.concepts().stream().map(ConceptView::name).toList();
                    if (!insightTool.configured()) {
                        String answer = "对齐状态=" + context.status() + "，种子类=" + concepts
                                + "，映射表=" + report.tables().size() + "。未配置大模型，已跳过 SQL。";
                        return new AskFlowNode.Result(
                                Map.of("partial", true, "answer", answer, "concepts", concepts),
                                "answered",
                                null);
                    }
                    AskInsightTool.Result result =
                            insightTool.execute(question, context, scope, report, recorder.id(), tools);
                    ref.set(result);
                    String answer = result.answer() == null || result.answer().isBlank()
                            ? "（模型未返回文本，请查看 sql/metadata 事件）"
                            : result.answer();
                    Map<String, Object> outputs = new LinkedHashMap<>();
                    outputs.put("answer", answer);
                    outputs.put("tool", "run_readonly_sql");
                    if (result.query() != null) {
                        outputs.put(
                                "rowCount",
                                result.query().rows() == null ? 0 : result.query().rows().size());
                        outputs.put(
                                "columns",
                                result.query().columns() == null
                                        ? List.of()
                                        : result.query().columns().stream().map(c -> c.name()).toList());
                    }
                    return new AskFlowNode.Result(outputs, "answered", null);
                });
        if ("error".equals(node.outcome())) {
            recorder.emit("error", Map.of("message", node.error() == null ? "分析工具失败" : node.error()));
            return;
        }
        Map<String, Object> outputs = node.outputs();
        String answerText = String.valueOf(outputs.get("answer"));
        if (Boolean.TRUE.equals(outputs.get("partial"))) {
            @SuppressWarnings("unchecked")
            List<String> concepts = (List<String>) outputs.getOrDefault("concepts", List.of());
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "已完成本体对齐与元数据核对；请在「模型」配置可用大模型以生成 SQL 并作答",
                            "candidates",
                            concepts));
        }
        AskInsightTool.Result insight = ref.get();
        recorder.emit("agent", Map.of("thought", answerText));
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("text", answerText);
        answer.put("answer", answerText);
        if (Boolean.TRUE.equals(outputs.get("partial"))) {
            answer.put("partial", true);
        }
        if (insight != null && insight.query() != null) {
            answer.put("rows", insight.query().rows());
            answer.put("columns", insight.query().columns());
            answer.put("rowCount", outputs.get("rowCount"));
        }
        recorder.emit("answer", answer);
    }

    private void emitOntologyClarify(AskRunRecorder recorder, BusinessContext context) {
        if (context == null) {
            recorder.emit("clarify", Map.of("message", "未能对齐到本体概念，请换个说法或补充实体", "candidates", List.of()));
            return;
        }
        if (OntologyTools.STATUS_AMBIGUOUS.equals(context.status())) {
            recorder.emit(
                    "clarify",
                    Map.of("message", "问题命中多个本体概念，请明确指哪一个", "candidates", context.matches()));
            return;
        }
        if (context.concepts().isEmpty() || OntologyTools.STATUS_NO_MATCH.equals(context.status())) {
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "没有在本体中找到问题涉及的业务对象，你想分析的是哪一类？",
                            "candidates",
                            tools.listConceptLabels(6)));
        }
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

    private void saveRun(AskRunRecorder recorder) {
        if (feedbackStore == null) {
            return;
        }
        try {
            feedbackStore.saveRun(recorder.toRun(System.currentTimeMillis()));
        } catch (RuntimeException e) {
            log.warn("问数记录保存失败 runId={}: {}", recorder.id(), e.toString());
        }
    }
}
