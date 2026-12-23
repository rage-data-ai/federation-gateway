package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.tool.Toolkit;

/** Insight tool: plans a read-only query through the SQL tool and returns an answer. */
@Component
public class AskInsightTool {

    private final AgentScopeModelFactory models;
    private final AskPromptService prompts;

    public AskInsightTool(AgentScopeModelFactory models, AskPromptService prompts) {
        this.models = models;
        this.prompts = prompts;
    }

    public boolean configured() {
        return models.configured();
    }

    public Result execute(
            String question,
            BusinessContext context,
            SqlGuard.Scope scope,
            MetadataReport report,
            String sessionId,
            AskAgentTools tools) {
        return execute(question, context, scope, report, sessionId, tools, List.of());
    }

    public Result execute(
            String question,
            BusinessContext context,
            SqlGuard.Scope scope,
            MetadataReport report,
            String sessionId,
            AskAgentTools tools,
            List<Map<String, Object>> fewShotExamples) {
        List<String> seeds = context.concepts().stream().map(c -> c.name()).toList();
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(tools.insightSqlTool(scope));
        String examples = formatFewShot(fewShotExamples);
        String base = """
                你是联邦问数 DataInsight 环节。上游已完成：本体对齐 → TBox SPARQL → 映射表抽取 → 元数据核对。
                只允许调用 run_readonly_sql 执行 SELECT（表名必须 catalog.schema.table，且仅限：%s）。
                禁止编造未工具返回的数字；根据查询结果给出简明结论。
                种子类：%s
                元数据问题数：%d
                %s
                """.formatted(
                String.join(", ", scope.tables()),
                String.join(", ", seeds),
                report.issues().size(),
                examples);
        String system = prompts == null ? base : prompts.compose(base);
        try (ReActAgent agent = ReActAgent.builder()
                .name("ask-insight")
                .sysPrompt(system)
                .model(models.create())
                .toolkit(toolkit)
                .maxIters(8)
                .build()) {
            RuntimeContext ctx = RuntimeContext.builder().sessionId(sessionId).userId("ask").build();
            Msg reply = agent.call(question, ctx).block();
            return new Result(reply == null ? "" : reply.getTextContent(), tools.lastSqlResult());
        }
    }

    public static String formatFewShot(List<Map<String, Object>> fewShotExamples) {
        if (fewShotExamples == null || fewShotExamples.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder("示例（问题 + 完整 SQL）：\n");
        for (Map<String, Object> example : fewShotExamples) {
            text.append("问题：").append(example.getOrDefault("question", "")).append('\n');
            text.append("SQL：").append(example.getOrDefault("sql", "")).append('\n');
        }
        return text.toString();
    }

    public record Result(String answer, QueryResponse query) {
    }
}
