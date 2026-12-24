package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.SqlScopeBuilder;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPrompt;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.model.QueryRequest;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlGuard;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlTemplates;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import tools.jackson.databind.ObjectMapper;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * AgentScope 白名单工具：对齐 / SPARQL / 元数据核对 / 只读 SQL / 知识检索 / 提示词列表。
 */
public class AskAgentTools {

    private final GatewayUser user = GatewayUser.current();
    private final OntologyTools ontologyTools;
    private final OntologyEntityViews views;
    private final OntologyQueryService queryService;
    private final QueryService sqlService;
    private final ObjectMapper mapper;
    private final MetadataStore metadataStore;
    private final AskKnowledgeService knowledge;
    private final AskPromptService prompts;
    private final MetadataVerifier metadataVerifier;
    private final double minConfidence;
    private int fewShotTopK = 3;
    private final AtomicReference<AskListener> listener = new AtomicReference<>((event, data) -> {
    });
    private final AtomicReference<BusinessContext> context = new AtomicReference<>();
    private final AtomicReference<SqlGuard.Scope> activeScope = new AtomicReference<>();
    private final AtomicReference<QueryResponse> lastSql = new AtomicReference<>();

    public AskAgentTools(
            OntologyTools ontologyTools,
            OntologyEntityViews views,
            OntologyQueryService queryService,
            QueryService sqlService,
            ObjectMapper mapper,
            MetadataStore metadataStore,
            MetadataVerifier metadataVerifier,
            double minConfidence,
            AskKnowledgeService knowledge,
            AskPromptService prompts) {
        this.ontologyTools = ontologyTools;
        this.views = views;
        this.queryService = queryService;
        this.sqlService = sqlService;
        this.mapper = mapper;
        this.metadataStore = metadataStore;
        this.metadataVerifier = metadataVerifier;
        this.minConfidence = minConfidence;
        this.knowledge = knowledge;
        this.prompts = prompts;
    }

    public void setFewShotTopK(int fewShotTopK) {
        this.fewShotTopK = Math.max(1, fewShotTopK);
    }

    public void bind(AskListener listener, BusinessContext context) {
        this.listener.set(listener == null ? (event, data) -> {
        } : listener);
        this.context.set(context);
        this.activeScope.set(null);
        this.lastSql.set(null);
    }

    public QueryResponse lastSqlResult() {
        return lastSql.get();
    }

    public List<AskKnowledgeService.Match> executeSearchKnowledge(String question, int topK) {
        return knowledge == null ? List.of() : knowledge.search(question, topK);
    }

    public KnowledgeResult executeKnowledge(String question, int topK, double threshold) {
        List<AskKnowledgeService.Match> matches = executeSearchKnowledge(question, topK);
        List<Map<String, Object>> hits = new ArrayList<>();
        for (AskKnowledgeService.Match match : matches) {
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("id", match.knowledge().id());
            hit.put("score", match.score());
            hit.put("question", match.knowledge().question());
            hit.put("answer", match.knowledge().answerPair() == null ? null : match.knowledge().answerPair().answer());
            hit.put("sql", match.knowledge().answerPair() == null ? null : match.knowledge().answerPair().sql());
            hits.add(hit);
        }
        AskKnowledgeService.Match best = matches.isEmpty() ? null : matches.get(0);
        String answer = best == null || best.knowledge().answerPair() == null
                ? null
                : best.knowledge().answerPair().answer();
        boolean answered = best != null && best.score() >= threshold && answer != null && !answer.isBlank();
        List<Map<String, Object>> fewShot = new ArrayList<>();
        if (!answered) {
            int limit = fewShotTopK;
            for (AskKnowledgeService.Match match : matches) {
                String sql = match.knowledge().answerPair() == null ? null : match.knowledge().answerPair().sql();
                if (sql == null || sql.isBlank()) {
                    continue;
                }
                Map<String, Object> example = new LinkedHashMap<>();
                example.put("question", match.knowledge().question());
                example.put("sql", sql);
                example.put("score", match.score());
                fewShot.add(example);
                if (fewShot.size() >= limit) {
                    break;
                }
            }
        }
        return new KnowledgeResult(
                hits, best == null ? null : best.score(), best == null ? null : best.knowledge().id(), answer,
                best == null || best.knowledge().answerPair() == null ? null : best.knowledge().answerPair().sql(),
                answered ? "answered" : "continue",
                fewShot);
    }

    public record KnowledgeResult(
            List<Map<String, Object>> hits, Double bestScore, Long knowledgeId, String answer, String sql,
            String outcome, List<Map<String, Object>> fewShotExamples) {}

    /**
     * DataInsight 专用工具面：只暴露 {@code run_readonly_sql}。
     * AgentScope 的 {@code enableTools} 仅作用于 MCP，对本注解工具无效。
     */
    public AskInsightSqlTool insightSqlTool(SqlGuard.Scope scope) {
        activeScope.set(scope);
        return new AskInsightSqlTool();
    }

    /** Insight 阶段窄工具：委托同一套 SqlGuard / listener / lastSql 状态。 */
    public final class AskInsightSqlTool {
        @Tool(name = "run_readonly_sql", description = "执行只读联邦 SQL（须通过 SqlGuard.inspect），返回预览行", readOnly = true)
        public String runReadonlySql(
                @ToolParam(name = "sql", description = "SELECT SQL，表名 catalog.schema.table") String sql)
                throws Exception {
            return AskAgentTools.this.runReadonlySql(sql);
        }
    }

    @Tool(name = "align_question", description = "对用户问题做本体概念对齐，返回命中的类/属性/关系与置信度", readOnly = true)
    public String alignQuestion(@ToolParam(name = "question", description = "用户自然语言问题") String question)
            throws Exception {
        BusinessContext ctx = ontologyTools.businessContext(question, java.util.Set.of());
        context.set(ctx);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", ctx.status());
        payload.put("confidence", ctx.confidence());
        payload.put("hits", ctx.matches());
        listener.get().emit("align", payload);
        return mapper.writeValueAsString(payload);
    }

    @Tool(name = "align_business_context", description = "将问题和用户消歧选择解析为本体业务上下文", readOnly = true)
    public String alignBusinessContext(
            @ToolParam(name = "question", description = "用户问题") String question,
            @ToolParam(name = "selectedEntities", description = "用户选定的实体名称，可为空") List<String> selectedEntities)
            throws Exception {
        BusinessContext ctx = executeAlignBusinessContext(question, selectedEntities);
        return mapper.writeValueAsString(ctx);
    }

    public BusinessContext executeAlignBusinessContext(String question, List<String> selectedEntities) {
        BusinessContext ctx = ontologyTools.businessContext(
                question, selectedEntities == null ? java.util.Set.of() : java.util.Set.copyOf(selectedEntities));
        context.set(ctx);
        return ctx;
    }

    @Tool(name = "check_answerability", description = "检查本体对齐上下文是否足以继续生成 SQL", readOnly = true)
    public String checkAnswerability() throws Exception {
        return mapper.writeValueAsString(executeCheckAnswerability(context.get()));
    }

    public AnswerabilityChecker.Answerability executeCheckAnswerability(BusinessContext ctx) {
        return AnswerabilityChecker.check(ctx, ontologyTools.listConcepts(), minConfidence);
    }

    public AnswerabilityChecker.Answerability executeAnswerability(String question) {
        BusinessContext ctx = executeAlignBusinessContext(question, List.of());
        AnswerabilityChecker.Answerability result = executeCheckAnswerability(ctx);
        List<String> uncovered = AnswerabilityChecker.uncoveredPhrases(question, ctx);
        if (!uncovered.isEmpty() && !result.answerable()) {
            List<String> gaps = new ArrayList<>(result.gaps());
            gaps.add("可能未覆盖：" + String.join("、", uncovered));
            return new AnswerabilityChecker.Answerability(
                    result.answerable(), result.coverage(), result.status(), result.matchedTerms(), gaps, result.suggestion());
        }
        return result;
    }

    /**
     * 从对齐命中的概念读取本体预置 {@code Concept.table}，产出 conceptTables。
     * 不做推断、不跑元数据；只是显式暴露「概念 → 物理表」查找。
     */
    @Tool(name = "resolve_concept_tables", description = "读取对齐概念上预置的 Concept.table，产出 conceptTables", readOnly = true)
    public String resolveConceptTables() throws Exception {
        return mapper.writeValueAsString(executeResolveConceptTables(context.get()));
    }

    public Map<String, Object> executeResolveConceptTables(BusinessContext ctx) {
        Map<String, String> conceptTables = new LinkedHashMap<>();
        List<Map<String, Object>> derivation = new ArrayList<>();
        if (ctx != null) {
            for (var concept : ctx.concepts()) {
                String table = concept.table() == null ? "" : concept.table().strip();
                conceptTables.put(concept.name(), table);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("concept", concept.name());
                row.put("labelZh", concept.labelZh() == null ? "" : concept.labelZh());
                row.put("table", table);
                row.put("lookup", "Concept.table");
                row.put("source", "ontology");
                derivation.add(row);
            }
        }
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("conceptTables", conceptTables);
        outputs.put("conceptTableDerivation", derivation);
        outputs.put("howConceptTables", "从本体对齐命中的每个 Concept 读取预置 table 字段（catalog.schema.table），不做推断");
        outputs.put("mappedCount", conceptTables.values().stream().filter(t -> t != null && !t.isBlank()).count());
        return outputs;
    }

    public List<OntologyTools.ConceptSummary> listConcepts() {
        return ontologyTools.listConcepts();
    }

    @Tool(name = "build_sql_scope", description = "根据本体上下文与已解析的 conceptTables 导出允许查询的物理表和大表时间列", readOnly = true)
    public String buildSqlScope(
            @ToolParam(name = "conceptTables", description = "概念→物理表映射，来自 resolve_concept_tables") Map<String, String> conceptTables)
            throws Exception {
        return mapper.writeValueAsString(executeBuildSqlScope(context.get(), conceptTables));
    }

    public SqlGuard.Scope executeBuildSqlScope(BusinessContext ctx) {
        return executeBuildSqlScope(ctx, null);
    }

    public SqlGuard.Scope executeBuildSqlScope(BusinessContext ctx, Map<String, String> conceptTables) {
        context.set(ctx);
        return SqlScopeBuilder.from(ctx, conceptTables);
    }

    @Tool(name = "verify_ask_metadata", description = "核对当前本体上下文映射表的采集元数据", readOnly = true)
    public String verifyAskMetadata() throws Exception {
        return mapper.writeValueAsString(executeVerifyAskMetadata(context.get()));
    }

    public MetadataVerifier.MetadataReport executeVerifyAskMetadata(BusinessContext ctx) {
        context.set(ctx);
        MetadataVerifier.MetadataReport report = metadataVerifier.verify(ctx, false);
        return report.issues().stream().anyMatch(issue -> issue.startsWith("元数据中没有表"))
                ? metadataVerifier.verify(ctx, true)
                : report;
    }

    @Tool(name = "query_class_neighborhood", description = "查询本体类的邻域关系和属性", readOnly = true)
    public String queryClassNeighborhood(@ToolParam(name = "className", description = "本体类名称") String className)
            throws Exception {
        Map<String, Object> result = executeClassNeighborhood(className);
        listener.get().emit("tbox", result);
        return mapper.writeValueAsString(result);
    }

    public Map<String, Object> executeClassNeighborhood(String className) throws Exception {
        String sparql = OntologySparqlGuard.requireSafeSelect(OntologySparqlTemplates.classNeighborhood(className));
        var result = queryService.select(sparql, true);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("className", className);
        payload.put("sparql", sparql);
        payload.put("columns", result.columns());
        payload.put("rows", result.rows());
        payload.put("relations", views.relatedViaSparql(className));
        payload.put("attributes", views.attributesViaSparql(className));
        return payload;
    }

    @Tool(name = "class_neighborhood", description = "对某个本体类执行 SPARQL 邻域查询（层级/关系/属性）", readOnly = true)
    public String classNeighborhood(@ToolParam(name = "className", description = "类本地名，如 Alert") String className)
            throws Exception {
        return queryClassNeighborhood(className);
    }

    @Tool(name = "sparql_select", description = "执行受限 SPARQL SELECT（仅本体 TBox，禁止写操作）", readOnly = true)
    public String sparqlSelect(@ToolParam(name = "query", description = "SPARQL SELECT") String query) throws Exception {
        String safe = OntologySparqlGuard.requireSafeSelect(query);
        var result = queryService.select(safe, true);
        Map<String, Object> payload = Map.of("columns", result.columns(), "rows", result.rows(), "sparql", safe);
        listener.get().emit("agent", Map.of("tool", "sparql_select", "resultSummary", result.rows().size() + " rows"));
        return mapper.writeValueAsString(payload);
    }

    @Tool(
            name = "verify_metadata",
            description = "核对映射表是否已采集元数据及列是否存在；写 SQL 前应调用",
            readOnly = true)
    public String verifyMetadata(
            @ToolParam(name = "table", description = "可选：catalog.schema.table；空则核对当前对齐范围内全部表") String table)
            throws Exception {
        BusinessContext ctx = context.get();
        SqlGuard.Scope scope = activeScope.get() == null ? SqlScopeBuilder.from(ctx) : activeScope.get();
        List<String> targets = new ArrayList<>();
        if (table != null && !table.isBlank()) {
            targets.add(table.strip().toLowerCase(Locale.ROOT));
        } else {
            targets.addAll(scope.tables());
        }
        if (targets.isEmpty()) {
            return mapper.writeValueAsString(Map.of(
                    "ok", false, "issues", List.of("当前对齐结果没有表映射，无法核对元数据")));
        }
        List<Map<String, Object>> tables = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        for (String name : targets) {
            if (metadataStore == null) {
                issues.add(name + "：元数据存储不可用");
                continue;
            }
            var found = metadataStore.find(name);
            if (found.isEmpty()) {
                issues.add(name + "：元数据中不存在，请先采集");
                tables.add(Map.of("table", name, "present", false, "columns", List.of()));
                continue;
            }
            TableSnapshot snap = found.get();
            List<String> cols = snap.getColumns() == null
                    ? List.of()
                    : snap.getColumns().stream().map(c -> c.getName()).toList();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("table", name);
            row.put("present", true);
            row.put("columns", cols);
            String timeCol = scope.largeTables().get(name);
            if (timeCol != null) {
                row.put("timeColumn", timeCol);
                if (cols.stream().noneMatch(c -> c.equalsIgnoreCase(timeCol))) {
                    issues.add(name + "：大表时间列 " + timeCol + " 不在已采集列中");
                }
            }
            tables.add(row);
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("ok", issues.isEmpty());
        report.put("tables", tables);
        report.put("issues", issues);
        listener.get().emit("agent", Map.of(
                "tool",
                "verify_metadata",
                "resultSummary",
                issues.isEmpty() ? tables.size() + " tables ok" : issues.size() + " issues"));
        return mapper.writeValueAsString(report);
    }

    @Tool(name = "run_readonly_sql", description = "执行只读联邦 SQL（须通过 SqlGuard.inspect），返回预览行", readOnly = true)
    public String runReadonlySql(@ToolParam(name = "sql", description = "SELECT SQL，表名 catalog.schema.table") String sql)
            throws Exception {
        BusinessContext ctx = context.get();
        if (ctx == null || ctx.concepts().isEmpty()) {
            return "当前没有本体对齐上下文，无法执行 SQL";
        }
        SqlGuard.Scope scope = activeScope.get() == null ? SqlScopeBuilder.from(ctx) : activeScope.get();
        if (scope.tables().isEmpty()) {
            return "无表映射，禁止执行 SQL";
        }
        GatewayUser previous = GatewayUser.current();
        try {
            // AgentScope 可在线程池中执行工具；按问数发起人的身份执行查询。
            GatewayUser.set(user);
            String normalized = SqlGuard.inspect(sql, scope);
            QueryRequest request = new QueryRequest();
            request.setSql(normalized);
            QueryResponse response = sqlService.execute(request);
            lastSql.set(response);
            if (!response.success()) {
                listener.get().emit("sql", Map.of("sql", normalized, "status", "failed", "error", "查询执行失败"));
                return "查询执行失败，请检查 SQL";
            }
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("sql", normalized);
            event.put("engine", response.engine());
            event.put("rowCount", response.rows() == null ? 0 : response.rows().size());
            event.put("status", "executed");
            listener.get().emit("sql", event);
            Map<String, Object> out = new LinkedHashMap<>(event);
            out.put(
                    "columns",
                    response.columns() == null
                            ? List.of()
                            : response.columns().stream().map(c -> c.name()).toList());
            out.put("preview", preview(response.rows()));
            return mapper.writeValueAsString(out);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? "failed" : e.getMessage();
            listener.get().emit("sql", Map.of("sql", sql == null ? "" : sql, "error", message, "status", "rejected"));
            return "SQL 失败：" + message;
        } finally {
            GatewayUser.set(previous);
        }
    }

    @Tool(name = "search_knowledge", description = "检索共享知识库中与问题相似的问答（只读）", readOnly = true)
    public String searchKnowledge(
            @ToolParam(name = "question", description = "检索问题") String question,
            @ToolParam(name = "topK", description = "返回条数，默认 5") Integer topK)
            throws Exception {
        if (knowledge == null) {
            return mapper.writeValueAsString(Map.of("hits", List.of()));
        }
        int k = topK == null || topK <= 0 ? AskKnowledgeService.DEFAULT_TOP_K : topK;
        List<AskKnowledgeService.Match> matches = executeSearchKnowledge(question, k);
        List<Map<String, Object>> hits = new ArrayList<>();
        for (AskKnowledgeService.Match match : matches) {
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("id", match.knowledge().id());
            hit.put("score", match.score());
            hit.put("question", match.knowledge().question());
            hit.put(
                    "answer",
                    match.knowledge().answerPair() == null
                            ? null
                            : match.knowledge().answerPair().answer());
            hits.add(hit);
        }
        listener.get().emit("knowledge", Map.of("hits", hits, "matches", hits));
        listener.get().emit("agent", Map.of("tool", "search_knowledge", "resultSummary", hits.size() + " hits"));
        return mapper.writeValueAsString(Map.of("hits", hits));
    }

    @Tool(name = "list_prompts", description = "列出当前用户可见的补充提示词（只读；正式注入由 Runtime 完成）", readOnly = true)
    public String listPrompts() throws Exception {
        if (prompts == null) {
            return mapper.writeValueAsString(Map.of("items", List.of()));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (AskPrompt prompt : prompts.list(null)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", prompt.id());
            row.put("scope", prompt.scope());
            row.put("status", prompt.status());
            row.put("preview", previewText(prompt.content(), 120));
            items.add(row);
        }
        listener.get().emit("agent", Map.of("tool", "list_prompts", "resultSummary", items.size() + " prompts"));
        return mapper.writeValueAsString(Map.of("items", items));
    }

    private static List<List<Object>> preview(List<List<Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.size() <= 20 ? rows : rows.subList(0, 20);
    }

    private static String previewText(String text, int max) {
        if (text == null) {
            return "";
        }
        String stripped = text.strip();
        return stripped.length() <= max ? stripped : stripped.substring(0, max) + "…";
    }
}
