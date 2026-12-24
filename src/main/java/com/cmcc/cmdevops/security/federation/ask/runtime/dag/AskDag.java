package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeActionWithConfig.node_async;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.CHECK_ANSWERABILITY;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.INSIGHT;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.KNOWLEDGE;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.METADATA;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.ONTOLOGY_ALIGN;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.RESOLVE_CONCEPT_TABLES;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.SQL_SCOPE;
import static com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskBlocks.TBOX_SPARQL;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAgentTools;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskInsightTool;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskResume;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.NodeSpec;

/** 只编译一次。条件边负责路由；节点只产出下游变量，或返回本轮唯一的终态。 */
public final class AskDag {

    private static final Logger log = LoggerFactory.getLogger(AskDag.class);
    private static final String SESSION = "ask.session";
    private static final String REPLY = "reply";
    private final AskInsightTool insightTool;
    private final double knowledgeThreshold;
    private final CompiledGraph graph;

    public record Reply(String event, Map<String, Object> payload) {
        static Reply revise(String message) {
            return new Reply("clarify", Map.of("action", "revise", "message", message, "candidates", List.of()));
        }
    }

    private record Session(AskAgentTools tools, AskRunRecorder recorder) {
    }

    @FunctionalInterface
    private interface Block {
        /** 返回 null 表示沿正常边继续，非空则结束本次请求。 */
        Reply execute(Session session, Map<String, Object> inputs, Map<String, Object> outputs) throws Exception;
    }

    public AskDag(AskInsightTool insightTool, double knowledgeThreshold) {
        this.insightTool = insightTool;
        this.knowledgeThreshold = knowledgeThreshold;
        try {
            StateGraph dag = new StateGraph();
            dag.addConditionalEdges(StateGraph.START,
                    edge_async(state -> state.value("entry", String.class).orElseThrow()),
                    Map.of("new", KNOWLEDGE.id(), "resume", ONTOLOGY_ALIGN.id()));
            add(dag, KNOWLEDGE, this::knowledge, ONTOLOGY_ALIGN);
            add(dag, ONTOLOGY_ALIGN, this::align, CHECK_ANSWERABILITY);
            add(dag, CHECK_ANSWERABILITY, this::check, RESOLVE_CONCEPT_TABLES);
            add(dag, RESOLVE_CONCEPT_TABLES, this::tables, TBOX_SPARQL);
            add(dag, TBOX_SPARQL, this::neighborhood, SQL_SCOPE);
            add(dag, SQL_SCOPE, this::scope, METADATA);
            add(dag, METADATA, this::metadata, INSIGHT);
            add(dag, INSIGHT, this::insight, null);
            graph = dag.compile(CompileConfig.builder().saverConfig(SaverConfig.builder().build()).build());
        } catch (GraphStateException e) {
            throw new IllegalStateException("问数 DAG 编译失败", e);
        }
    }

    public Reply run(String question, AskResume resume, boolean continuing, AskAgentTools tools, AskRunRecorder recorder) {
        RunnableConfig config = RunnableConfig.builder().threadId(recorder.id())
                .addMetadata(SESSION, new Session(tools, recorder)).build();
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("entry", continuing ? "resume" : "new");
        inputs.put("sys", Map.of("question", question, "selectedEntities", resume.selectedEntities(),
                "confirmedDefinitions", resume.confirmedDefinitions()));
        if (continuing) {
            inputs.put(KNOWLEDGE.id(), Map.of("fewShotExamples", resume.fewShotExamples()));
        }
        return graph.invoke(inputs, config).flatMap(state -> state.value(REPLY, Reply.class)).orElseThrow();
    }

    private static void add(StateGraph dag, NodeSpec spec, Block block, NodeSpec next) throws GraphStateException {
        dag.addNode(spec.id(), node_async((state, config) -> {
            Session session = (Session) config.metadata(SESSION).orElseThrow();
            return invoke(session, state, spec, block);
        }));
        if (next == null) {
            dag.addEdge(spec.id(), StateGraph.END);
        } else {
            dag.addConditionalEdges(spec.id(), edge_async(state -> state.data().containsKey(REPLY) ? "stop" : "continue"),
                    Map.of("stop", StateGraph.END, "continue", next.id()));
        }
    }

    private static Map<String, Object> invoke(Session session, OverAllState state, NodeSpec spec, Block block) {
        var recorder = session.recorder();
        long started = System.nanoTime();
        recorder.emit("stage", Map.of("id", spec.id(), "message", spec.title()));
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("nodeId", spec.id());
        trace.put("title", spec.title());
        trace.put("type", spec.type());
        trace.put("tool", spec.tool());
        Map<String, Object> outputs = new LinkedHashMap<>();
        Reply reply;
        try {
            Map<String, Object> inputs = DifyVariablePool.resolveInputs(state, spec.inputs());
            trace.put("inputs", inputs);
            trace.put("inputParams", DifyVariablePool.describeInputs(spec.inputs(), inputs));
            recorder.emit("node_start", new LinkedHashMap<>(trace));
            reply = block.execute(session, inputs, outputs);
        } catch (Exception e) {
            log.warn("问数节点失败 runId={} node={}", recorder.id(), spec.id(), e);
            if (!trace.containsKey("inputs")) {
                trace.put("inputs", Map.of());
                trace.put("inputParams", DifyVariablePool.describeInputs(spec.inputs(), Map.of()));
                recorder.emit("node_start", new LinkedHashMap<>(trace));
            }
            String message = spec.title() + "执行失败，请检查配置或重试";
            trace.put("error", message);
            reply = new Reply("error", Map.of("nodeId", spec.id(), "message", message));
        }
        String outcome = reply == null ? "continue" : "answer".equals(reply.event()) ? "answered" : reply.event();
        outputs.put("outcome", outcome);
        trace.put("outcome", outcome);
        trace.put("durationMs", (System.nanoTime() - started) / 1_000_000);
        trace.put("outputs", outputs);
        trace.put("outputParams", DifyVariablePool.describeOutputs(spec.outputs(), outputs));
        recorder.emit("node_finish", trace);
        return reply == null ? Map.of(spec.id(), outputs) : Map.of(spec.id(), outputs, REPLY, reply);
    }

    private Reply knowledge(Session s, Map<String, Object> in, Map<String, Object> out) {
        var result = s.tools().executeKnowledge((String) in.get("query"), (int) in.get("topK"), knowledgeThreshold);
        boolean answered = "answered".equals(result.outcome());
        out.put("hitCount", result.hits().size());
        out.put("bestScore", result.bestScore());
        out.put("shortCircuit", answered);
        out.put("hits", result.hits());
        out.put("knowledgeId", result.knowledgeId());
        out.put("answer", result.answer());
        out.put("sql", result.sql());
        out.put("fewShotExamples", result.fewShotExamples());
        if (!result.hits().isEmpty()) {
            s.recorder().emit("knowledge", Map.of("hits", result.hits(), "matches", result.hits()));
        }
        if (!answered) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", result.answer());
        payload.put("text", result.answer());
        payload.put("fromKnowledge", true);
        payload.put("knowledgeId", result.knowledgeId());
        payload.put("sql", result.sql());
        return new Reply("answer", payload);
    }

    @SuppressWarnings("unchecked")
    private Reply align(Session s, Map<String, Object> in, Map<String, Object> out) {
        List<String> selected = (List<String>) in.get("selectedEntities");
        BusinessContext ctx = s.tools().executeAlignBusinessContext((String) in.get("question"), selected);
        s.tools().bind(s.recorder(), ctx);
        out.put("context", ctx);
        out.put("status", ctx.status());
        out.put("confidence", ctx.confidence());
        out.put("concepts", ctx.concepts().stream().map(ConceptView::name).toList());
        out.put("seed", ctx.concepts().isEmpty() ? "" : ctx.concepts().getFirst().name());
        out.put("hits", ctx.matches());
        Reply decision = clarification(ctx, selected, s.tools());
        s.recorder().emit("align", Map.of("status", ctx.status(), "confidence", ctx.confidence(), "hits", ctx.matches()));
        s.recorder().emit("ontology", Map.of("mode", decision == null ? "deterministic" : "clarify", "context", ctx));
        return decision;
    }

    private static Reply clarification(BusinessContext ctx, List<String> selected, AskAgentTools tools) {
        if (!ctx.matches().stream().map(OntologyTools.EntityHit::name).toList().containsAll(selected)) {
            return Reply.revise("所选实体已失效，请重新提问");
        }
        if (OntologyTools.STATUS_AMBIGUOUS.equals(ctx.status())) {
            Map<String, List<Map<String, String>>> groups = new LinkedHashMap<>();
            for (var hit : ctx.matches()) {
                if (hit.matchedText() != null && !selected.contains(hit.name())) {
                    groups.computeIfAbsent(hit.matchedText().toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                            .add(candidate(hit.name(), hit.labelZh(), hit.kind()));
                }
            }
            for (var group : groups.entrySet()) {
                if (group.getValue().size() > 1) {
                    return new Reply("clarify", Map.of("action", "select", "candidates", group.getValue(),
                            "message", "「" + group.getKey() + "」有多个含义，请选择一个"));
                }
            }
            return Reply.revise("问题仍有歧义，请使用更明确的业务名称");
        }
        if (ctx.concepts().isEmpty() || OntologyTools.STATUS_NO_MATCH.equals(ctx.status())) {
            var options = tools.listConcepts().stream().filter(c -> !selected.contains(c.name())).limit(6)
                    .map(c -> candidate(c.name(), c.labelZh(), "concept")).toList();
            return options.isEmpty() ? Reply.revise("没有可用的业务对象，请补充本体概念后重新提问")
                    : new Reply("clarify", Map.of("action", "select", "candidates", options,
                            "message", "没有找到匹配的业务对象，你想分析哪一类？"));
        }
        return null;
    }

    private static Map<String, String> candidate(String name, String label, String kind) {
        return Map.of("name", name, "labelZh", label == null ? name : label, "kind", kind);
    }

    private Reply check(Session s, Map<String, Object> in, Map<String, Object> out) {
        BusinessContext ctx = (BusinessContext) in.get("context");
        var check = s.tools().executeCheckAnswerability(ctx);
        out.put("answerability", check);
        out.put("answerable", check.answerable());
        out.put("coverage", check.coverage());
        out.put("suggestion", check.suggestion());
        out.put("gaps", check.gaps());
        s.recorder().emit("answerability", check);
        if (!check.answerable()) {
            return Reply.revise(check.suggestion());
        }
        List<String> pending = ctx.axioms().stream().filter(a -> !a.certified())
                .map(AskInsightTool::definition).sorted().toList();
        out.put("definitions", pending);
        if (!pending.equals(in.get("confirmedDefinitions"))) {
            if (pending.isEmpty()) {
                return Reply.revise("待确认的业务口径已失效，请重新提问");
            }
            return new Reply("clarify", Map.of("action", "confirm", "candidates", List.of(),
                    "message", "以下口径尚未审定，是否仅在本次问数中使用？", "definitions", pending));
        }
        return null;
    }

    private Reply tables(Session s, Map<String, Object> in, Map<String, Object> out) {
        BusinessContext ctx = (BusinessContext) in.get("context");
        out.putAll(s.tools().executeResolveConceptTables(ctx));
        if (((Number) out.get("mappedCount")).intValue() != ctx.concepts().size()) {
            return Reply.revise("概念缺少物理表映射，请在本体中配置 catalog.schema.table 后重新提问");
        }
        return null;
    }

    private Reply neighborhood(Session s, Map<String, Object> in, Map<String, Object> out) throws Exception {
        out.putAll(s.tools().executeClassNeighborhood((String) in.get("className")));
        List<?> rows = (List<?>) out.get("rows");
        out.put("rowCount", rows.size());
        out.put("rows", rows.stream().limit(30).toList());
        s.recorder().emit("tbox", new LinkedHashMap<>(out));
        return null;
    }

    @SuppressWarnings("unchecked")
    private Reply scope(Session s, Map<String, Object> in, Map<String, Object> out) {
        var scope = s.tools().executeBuildSqlScope((BusinessContext) in.get("context"),
                (Map<String, String>) in.get("conceptTables"));
        out.put("scope", scope);
        out.put("tables", List.copyOf(scope.tables()));
        out.put("largeTables", scope.largeTables());
        out.put("tableCount", scope.tables().size());
        out.put("conceptTables", in.get("conceptTables"));
        return scope.tables().isEmpty() ? Reply.revise("没有允许查询的表，请检查本体映射") : null;
    }

    private Reply metadata(Session s, Map<String, Object> in, Map<String, Object> out) {
        var report = s.tools().executeVerifyAskMetadata((BusinessContext) in.get("context"));
        boolean recovery = !report.recovered().isEmpty();
        out.put("report", report);
        out.put("tables", report.tables());
        out.put("issues", report.issues());
        out.put("recovery", recovery);
        s.recorder().emit("metadata", Map.of("recovery", recovery, "report", report));
        if (!report.issues().isEmpty() || !report.scope().tables().containsAll((List<?>) in.get("tables"))) {
            return Reply.revise("元数据核对未通过，请检查表和列的映射、重新采集元数据后再提问");
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Reply insight(Session s, Map<String, Object> in, Map<String, Object> out) {
        BusinessContext ctx = (BusinessContext) in.get("context");
        MetadataReport report = (MetadataReport) in.get("metadata");
        List<String> concepts = ctx.concepts().stream().map(ConceptView::name).toList();
        out.put("concepts", concepts);
        if (!insightTool.configured()) {
            String text = "已对齐 " + String.join("、", concepts) + "，核对了 " + report.tables().size()
                    + " 张表。未配置大模型，已跳过 SQL。请在「模型」中配置后重新提问。";
            out.put("partial", true);
            out.put("answer", text);
            return new Reply("answer", Map.of("answer", text, "text", text, "partial", true));
        }
        var result = insightTool.execute((String) in.get("query"), ctx, (SqlGuard.Scope) in.get("scope"), report,
                s.recorder().id(), s.tools(), (List<Map<String, Object>>) in.get("fewShotExamples"));
        if (result.answer() == null || result.answer().isBlank() || result.query() != null && !result.query().success()) {
            return new Reply("error", Map.of("nodeId", INSIGHT.id(), "message", "分析未返回有效结果，请重试"));
        }
        out.put("answer", result.answer());
        out.put("partial", false);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", result.answer());
        payload.put("text", result.answer());
        var query = result.query();
        if (query != null) {
            out.put("rowCount", query.rowCount());
            out.put("columns", query.columns() == null ? List.of() : query.columns().stream().map(c -> c.name()).toList());
            payload.put("rows", query.rows());
            payload.put("columns", query.columns());
            payload.put("rowCount", query.rowCount());
        }
        return new Reply("answer", payload);
    }
}
