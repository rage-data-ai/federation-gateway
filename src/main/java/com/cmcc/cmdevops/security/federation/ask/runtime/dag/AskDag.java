package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeActionWithConfig.node_async;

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
import com.cmcc.cmdevops.security.federation.ask.AskLabels;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.SqlScopeBuilder;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAgentTools;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAlignmentReview;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskGuide;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskInsightTool;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskResume;

/** 只编译一次。条件边负责路由；节点只产出下游变量，或返回本轮唯一的终态。 */
public final class AskDag {

    private static final Logger log = LoggerFactory.getLogger(AskDag.class);
    private static final String SESSION = "ask.session";
    private static final String REPLY = "reply";
    private static final String CONTEXT = "context";
    private static final String VERIFIED = "verified";
    private static final String KNOWLEDGE_RESULT = "knowledgeResult";
    private static final String REVIEW_SQL = "reviewSql";
    private static final String NEEDS_REVIEW = "needsReview";
    private static final Step KNOWLEDGE = new Step("knowledge", "知识检索", "tool");
    private static final Step ONTOLOGY_ALIGN = new Step("ontology_align", "本体对齐", "tool");
    private static final Step ALIGNMENT_REVIEW = new Step("alignment_review", "模型复核业务对象", "llm");
    private static final Step CHECK_ANSWERABILITY = new Step("check_answerability", "可答性检查", "tool");
    private static final Step METADATA = new Step("metadata", "核对表和列", "tool");
    private static final Step INSIGHT = new Step("insight", "生成答案", "llm");
    private final AskInsightTool insightTool;
    private final AskAlignmentReview alignmentReview;
    private final double knowledgeThreshold;
    private final CompiledGraph graph;

    public record Reply(String event, Map<String, Object> payload) {
        static Reply revise(String message) {
            return new Reply("clarify", Map.of("action", "revise", "message", message, "candidates", List.of()));
        }
    }

    private record Session(String question, AskResume resume, AskAgentTools tools, AskRunRecorder recorder) {
    }

    private record Step(String id, String title, String type) {
    }

    private record Verified(SqlGuard.Scope scope, MetadataReport metadata) {
    }

    @FunctionalInterface
    private interface Block {
        Map<String, Object> execute(Session session, OverAllState state, Evidence evidence);
    }

    /** 展示用证据不参与路由和下游取值。 */
    private record Evidence(Map<String, Object> inputs, Map<String, Object> outputs) {
        Evidence() {
            this(new LinkedHashMap<>(), new LinkedHashMap<>());
        }
    }

    public AskDag(AskInsightTool insightTool, AskAlignmentReview alignmentReview, double knowledgeThreshold) {
        this.insightTool = insightTool;
        this.alignmentReview = alignmentReview;
        this.knowledgeThreshold = knowledgeThreshold;
        try {
            StateGraph dag = new StateGraph();
            dag.addConditionalEdges(StateGraph.START,
                    edge_async(state -> state.value("entry", String.class).orElseThrow()),
                    Map.of("new", KNOWLEDGE.id(), "resume", ONTOLOGY_ALIGN.id()));
            add(dag, KNOWLEDGE, this::knowledge, ONTOLOGY_ALIGN);
            dag.addNode(ONTOLOGY_ALIGN.id(),
                    node_async((state, config) -> invoke(session(config), state, ONTOLOGY_ALIGN, this::align)));
            dag.addConditionalEdges(ONTOLOGY_ALIGN.id(), edge_async(state -> state.data().containsKey(REPLY) ? "stop"
                    : state.data().containsKey(NEEDS_REVIEW) ? "review" : "continue"),
                    Map.of("stop", StateGraph.END, "review", ALIGNMENT_REVIEW.id(), "continue", CHECK_ANSWERABILITY.id()));
            add(dag, ALIGNMENT_REVIEW, this::review, CHECK_ANSWERABILITY);
            add(dag, CHECK_ANSWERABILITY, this::check, METADATA);
            add(dag, METADATA, this::metadata, INSIGHT);
            add(dag, INSIGHT, this::insight, null);
            graph = dag.compile(CompileConfig.builder().saverConfig(SaverConfig.builder().build()).build());
        } catch (GraphStateException e) {
            throw new IllegalStateException("问数 DAG 编译失败", e);
        }
    }

    public Reply run(String question, AskResume resume, boolean continuing, AskAgentTools tools, AskRunRecorder recorder) {
        RunnableConfig config = RunnableConfig.builder().threadId(recorder.id())
                .addMetadata(SESSION, new Session(question, resume, tools, recorder)).build();
        return graph.invoke(Map.of("entry", continuing ? "resume" : "new"), config)
                .flatMap(state -> state.value(REPLY, Reply.class)).orElseThrow();
    }

    private static Session session(RunnableConfig config) {
        return (Session) config.metadata(SESSION).orElseThrow();
    }

    private static void add(StateGraph dag, Step spec, Block block, Step next) throws GraphStateException {
        dag.addNode(spec.id(), node_async((state, config) -> invoke(session(config), state, spec, block)));
        if (next == null) {
            dag.addEdge(spec.id(), StateGraph.END);
        } else {
            dag.addConditionalEdges(spec.id(), edge_async(state -> state.data().containsKey(REPLY) ? "stop" : "continue"),
                    Map.of("stop", StateGraph.END, "continue", next.id()));
        }
    }

    private static Map<String, Object> invoke(Session session, OverAllState state, Step spec, Block block) {
        var recorder = session.recorder();
        long started = System.nanoTime();
        recorder.emit("stage", Map.of("id", spec.id(), "message", spec.title()));
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("nodeId", spec.id());
        trace.put("title", spec.title());
        trace.put("type", spec.type());
        recorder.emit("node_start", new LinkedHashMap<>(trace));
        var evidence = new Evidence();
        Map<String, Object> changes;
        try {
            changes = block.execute(session, state, evidence);
        } catch (RuntimeException e) {
            log.warn("问数节点失败 runId={} node={}", recorder.id(), spec.id(), e);
            String message = spec.title() + "执行失败，请检查配置或重试";
            trace.put("error", message);
            changes = stop(new Reply("error", Map.of("nodeId", spec.id(), "message", message)));
        }
        Reply reply = (Reply) changes.get(REPLY);
        String outcome = reply == null ? "continue" : "answer".equals(reply.event()) ? "answered" : reply.event();
        trace.put("outcome", outcome);
        trace.put("durationMs", (System.nanoTime() - started) / 1_000_000);
        trace.put("inputs", evidence.inputs());
        trace.put("outputs", evidence.outputs());
        recorder.emit("node_finish", trace);
        return changes;
    }

    private static Map<String, Object> stop(Reply reply) {
        return Map.of(REPLY, reply);
    }

    private Map<String, Object> knowledge(Session s, OverAllState state, Evidence evidence) {
        evidence.inputs().put("question", s.question());
        if (AskGuide.offTopic(s.question())) {
            return guide(s, evidence);
        }
        int topK = AskKnowledgeService.DEFAULT_TOP_K;
        evidence.inputs().put("topK", topK);
        var result = s.tools().executeKnowledge(s.question(), topK, knowledgeThreshold);
        boolean answered = "answered".equals(result.outcome());
        var out = evidence.outputs();
        out.put("hitCount", result.hits().size());
        out.put("hits", result.hits());
        out.put("exampleCount", result.fewShotExamples().size());
        s.recorder().setFewShotExamples(result.fewShotExamples());
        if (!result.hits().isEmpty()) {
            s.recorder().emit("knowledge", Map.of("hits", result.hits(), "matches", result.hits()));
        }
        if (!answered) {
            return Map.of(KNOWLEDGE_RESULT, result);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", result.answer());
        payload.put("text", result.answer());
        payload.put("fromKnowledge", true);
        payload.put("knowledgeId", result.knowledgeId());
        payload.put("sql", result.sql());
        return stop(new Reply("answer", payload));
    }

    private Map<String, Object> align(Session s, OverAllState state, Evidence evidence) {
        var selected = s.resume().selectedEntities();
        evidence.inputs().put("question", s.question());
        evidence.inputs().put("selectedEntities", selected);
        BusinessContext ctx = s.tools().executeAlignBusinessContext(s.question(), selected);
        var out = evidence.outputs();
        out.put("status", ctx.status());
        out.put("confidence", ctx.confidence());
        out.put("concepts", ctx.concepts().stream().map(AskDag::conceptLabel).toList());
        out.put("hits", ctx.matches());
        boolean unmatched = ctx.concepts().isEmpty() || OntologyTools.STATUS_NO_MATCH.equals(ctx.status());
        if (selected.isEmpty() && unmatched && !OntologyTools.STATUS_AMBIGUOUS.equals(ctx.status())
                && s.resume().confirmedDefinitions().isEmpty()) {
            if (!AskGuide.looksLikeDataQuestion(s.question())) {
                emitAlignment(s, ctx, "guidance");
                return guide(s, evidence);
            }
            emitAlignment(s, ctx, "deterministic");
            out.put("reviewPending", true);
            return Map.of(NEEDS_REVIEW, true);
        }
        Reply decision = clarification(ctx, selected, s.tools());
        emitAlignment(s, ctx, decision == null ? "deterministic" : "clarify");
        return decision == null ? Map.of(CONTEXT, ctx) : stop(decision);
    }

    private static void emitAlignment(Session s, BusinessContext ctx, String mode) {
        s.recorder().emit("align", Map.of("status", ctx.status(), "confidence", ctx.confidence(), "hits", ctx.matches()));
        s.recorder().emit("ontology", Map.of("mode", mode, "context", ctx));
    }

    private Map<String, Object> review(Session s, OverAllState state, Evidence evidence) {
        evidence.inputs().put("question", s.question());
        var result = s.tools().executeAlignmentReview(alignmentReview, s.question());
        evidence.outputs().put("status", result.status().code());
        return switch (result.status()) {
            case MATCHED -> {
                var ctx = result.context();
                evidence.outputs().put("concepts", ctx.concepts().stream().map(AskDag::conceptLabel).toList());
                emitAlignment(s, ctx, "review");
                yield Map.of(CONTEXT, ctx, REVIEW_SQL, result.sql());
            }
            case NO_CANDIDATE -> stop(Reply.revise("模型复核后仍无法确定匹配的业务对象。请补充要查询的对象或业务口径。"));
            case UNVERIFIED -> stop(Reply.revise("模型找到了候选业务对象，但 SQL 校验未通过。请补充查询口径或检查本体的表、字段与关联映射。"));
            case UNAVAILABLE -> stop(Reply.revise("暂时无法完成模型复核。请检查模型配置后重试，或在问题中写明业务对象。"));
        };
    }

    private static Map<String, Object> guide(Session s, Evidence evidence) {
        String text = AskGuide.message(concepts(s));
        evidence.outputs().put("guidance", true);
        evidence.outputs().put("answer", text);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", text);
        payload.put("text", text);
        payload.put("guidance", true);
        return stop(new Reply("answer", payload));
    }

    private static List<OntologyTools.ConceptSummary> concepts(Session s) {
        try {
            return s.tools().listConcepts();
        } catch (RuntimeException e) {
            log.warn("读取本体概念失败，问数引导改用不带对象列表的说明", e);
            return List.of();
        }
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
                            .add(candidate(hit.name(), AskLabels.displayOrFallback(hit.labelZh(), hit.name()), hit.kind()));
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
                    .map(c -> candidate(c.name(), AskLabels.displayOrFallback(c.labelZh(), c.name()), "concept")).toList();
            return options.isEmpty() ? Reply.revise("没有可用的业务对象，请补充本体概念后重新提问")
                    : new Reply("clarify", Map.of("action", "select", "candidates", options,
                            "message", "没有找到匹配的业务对象，你想分析哪一类？"));
        }
        return null;
    }

    private static Map<String, String> candidate(String name, String label, String kind) {
        return Map.of("name", name, "labelZh", label == null ? name : label, "kind", kind);
    }

    private static String conceptLabel(ConceptView concept) {
        List<String> attributeLabels = concept.attributes() == null
                ? List.of()
                : concept.attributes().stream().map(OntologyTools.AttributeView::labelZh).toList();
        return AskLabels.displayOrFallback(
                AskLabels.concept(concept.labelZh(), concept.aliases(), concept.comment(), attributeLabels),
                concept.labelZh());
    }

    private Map<String, Object> check(Session s, OverAllState state, Evidence evidence) {
        var ctx = state.value(CONTEXT, BusinessContext.class).orElseThrow();
        var confirmed = s.resume().confirmedDefinitions();
        evidence.inputs().put("confirmedDefinitions", confirmed);
        var out = evidence.outputs();
        var check = s.tools().executeCheckAnswerability(ctx);
        out.put("answerable", check.answerable());
        out.put("coverage", check.coverage());
        out.put("suggestion", check.suggestion());
        out.put("gaps", check.gaps());
        s.recorder().emit("answerability", check);
        if (!check.answerable()) {
            return stop(Reply.revise(check.suggestion()));
        }
        List<String> pending = ctx.axioms().stream().filter(a -> !a.certified())
                .map(AskInsightTool::definition).sorted().toList();
        out.put("definitions", pending);
        if (!pending.equals(confirmed)) {
            if (pending.isEmpty()) {
                return stop(Reply.revise("待确认的业务口径已失效，请重新提问"));
            }
            return stop(new Reply("clarify", Map.of("action", "confirm", "candidates", List.of(),
                    "message", "以下口径尚未审定，是否仅在本次问数中使用？", "definitions", pending)));
        }
        return Map.of();
    }

    private Map<String, Object> metadata(Session s, OverAllState state, Evidence evidence) {
        var ctx = state.value(CONTEXT, BusinessContext.class).orElseThrow();
        var missing = ctx.concepts().stream().filter(c -> c.table() == null || c.table().isBlank())
                .map(ConceptView::name).toList();
        if (!missing.isEmpty()) {
            evidence.outputs().put("unmappedConcepts", missing);
            return stop(Reply.revise("概念缺少物理表映射，请在本体中配置 catalog.schema.table 后重新提问"));
        }
        var scope = SqlScopeBuilder.from(ctx);
        evidence.inputs().put("mappedTables", scope.tables());
        if (scope.tables().isEmpty()) {
            return stop(Reply.revise("没有允许查询的表，请检查本体映射"));
        }
        var report = s.tools().executeVerifyAskMetadata(ctx);
        boolean recovery = !report.recovered().isEmpty();
        var out = evidence.outputs();
        out.put("tables", report.tables());
        out.put("issues", report.issues());
        out.put("recovery", recovery);
        s.recorder().emit("metadata", Map.of("recovery", recovery, "report", report));
        if (!report.issues().isEmpty() || !report.scope().tables().containsAll(scope.tables())) {
            return stop(Reply.revise("元数据核对未通过，请检查表和列的映射、重新采集元数据后再提问"));
        }
        return Map.of(VERIFIED, new Verified(scope, report));
    }

    private Map<String, Object> insight(Session s, OverAllState state, Evidence evidence) {
        var ctx = state.value(CONTEXT, BusinessContext.class).orElseThrow();
        var verified = state.value(VERIFIED, Verified.class).orElseThrow();
        var examples = state.value(KNOWLEDGE_RESULT, AskAgentTools.KnowledgeResult.class)
                .map(AskAgentTools.KnowledgeResult::fewShotExamples).orElseGet(s.resume()::fewShotExamples);
        var report = verified.metadata();
        List<String> concepts = ctx.concepts().stream().map(ConceptView::name).toList();
        evidence.inputs().put("question", s.question());
        evidence.inputs().put("tables", verified.scope().tables());
        evidence.inputs().put("exampleCount", examples.size());
        var out = evidence.outputs();
        if (!insightTool.configured()) {
            String text = "已对齐 " + String.join("、", concepts) + "，核对了 " + report.tables().size()
                    + " 张表。未配置大模型，已跳过 SQL。请在「模型」中配置后重新提问。";
            out.put("partial", true);
            return stop(new Reply("answer", Map.of("answer", text, "text", text, "partial", true)));
        }
        String reviewSql = state.value(REVIEW_SQL, String.class).orElse(null);
        var result = insightTool.execute(s.question(), ctx, verified.scope(), report,
                s.recorder().id(), s.tools(), examples, reviewSql, s.recorder());
        if (result.answer() == null || result.answer().isBlank()
                || (result.query() == null ? reviewSql != null : !result.query().success())) {
            String message = "分析未返回有效结果，请重试";
            out.put("message", message);
            return stop(new Reply("error", Map.of("nodeId", INSIGHT.id(), "message", message)));
        }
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
        return stop(new Reply("answer", payload));
    }
}
