package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.model.QueryRequest;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import tools.jackson.databind.ObjectMapper;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 问数业务操作；仅向 AgentScope 暴露有明确白名单的只读 SQL。
 */
public class AskAgentTools {

    private final GatewayUser user = GatewayUser.current();
    private final OntologyTools ontologyTools;
    private final QueryService sqlService;
    private final ObjectMapper mapper;
    private final AskKnowledgeService knowledge;
    private final MetadataVerifier metadataVerifier;
    private final double minConfidence;
    private int fewShotTopK = 3;
    private final AtomicReference<QueryResponse> lastSql = new AtomicReference<>();

    public AskAgentTools(
            OntologyTools ontologyTools,
            QueryService sqlService,
            ObjectMapper mapper,
            MetadataVerifier metadataVerifier,
            double minConfidence,
            AskKnowledgeService knowledge) {
        this.ontologyTools = ontologyTools;
        this.sqlService = sqlService;
        this.mapper = mapper;
        this.metadataVerifier = metadataVerifier;
        this.minConfidence = minConfidence;
        this.knowledge = knowledge;
    }

    public void setFewShotTopK(int fewShotTopK) {
        this.fewShotTopK = Math.max(1, fewShotTopK);
    }

    public QueryResponse lastSqlResult() {
        return lastSql.get();
    }

    private List<AskKnowledgeService.Match> executeSearchKnowledge(String question, int topK) {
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
    public AskInsightSqlTool insightSqlTool(SqlGuard.Scope scope, AskListener listener) {
        return new AskInsightSqlTool(scope, listener);
    }

    /** Insight 阶段窄工具：委托同一套 SqlGuard / listener / lastSql 状态。 */
    public final class AskInsightSqlTool {
        private final SqlGuard.Scope scope;
        private final AskListener listener;

        private AskInsightSqlTool(SqlGuard.Scope scope, AskListener listener) {
            this.scope = scope;
            this.listener = listener;
        }

        @Tool(name = "run_readonly_sql", description = "执行只读联邦 SQL（须通过 SqlGuard.inspect），返回预览行", readOnly = true)
        public String runReadonlySql(
                @ToolParam(name = "sql", description = "SELECT SQL，表名 catalog.schema.table") String sql)
                throws Exception {
            return executeSql(sql, scope, listener);
        }
    }

    public BusinessContext executeAlignBusinessContext(String question, List<String> selectedEntities) {
        return ontologyTools.businessContext(
                question, selectedEntities == null ? java.util.Set.of() : java.util.Set.copyOf(selectedEntities));
    }

    public AskAlignmentReview.Result executeAlignmentReview(AskAlignmentReview review, String question) {
        return review.review(question, user);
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

    public List<OntologyTools.ConceptSummary> listConcepts() {
        return ontologyTools.listConcepts();
    }

    public MetadataVerifier.MetadataReport executeVerifyAskMetadata(BusinessContext ctx) {
        MetadataVerifier.MetadataReport report = metadataVerifier.verify(ctx, false);
        return report.issues().stream().anyMatch(issue -> issue.startsWith("元数据中没有表"))
                ? metadataVerifier.verify(ctx, true)
                : report;
    }

    private String executeSql(String sql, SqlGuard.Scope scope, AskListener listener) throws Exception {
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
                listener.emit("sql", Map.of("sql", normalized, "status", "failed", "error", "查询执行失败"));
                return "查询执行失败，请检查 SQL";
            }
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("sql", normalized);
            event.put("engine", response.engine());
            event.put("rowCount", response.rows() == null ? 0 : response.rows().size());
            event.put("status", "executed");
            listener.emit("sql", event);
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
            listener.emit("sql", Map.of("sql", sql == null ? "" : sql, "error", message, "status", "rejected"));
            return "SQL 失败：" + message;
        } finally {
            GatewayUser.set(previous);
        }
    }

    private static List<List<Object>> preview(List<List<Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.size() <= 20 ? rows : rows.subList(0, 20);
    }
}
