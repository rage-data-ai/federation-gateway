package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.ColumnInfo;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.TableInfo;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.EntityHit;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAgentTools;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskInsightTool;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;

class AskDagTest {

    @Test
    void metadataMissGoesToFail() {
        AskAgentTools tools = continuingTools();
        when(tools.executeVerifyAskMetadata(any())).thenReturn(new MetadataReport(
                List.of(), List.of("元数据中没有表 ck81.pangu.alert"), List.of()));
        List<String> events = run(tools, unconfiguredInsight(), "高危告警有多少");
        assertTrue(events.contains("error"));
        assertTrue(events.contains("node_finish"));
    }

    @Test
    void insightFailureGoesToFail() {
        AskAgentTools tools = continuingTools();
        AskInsightTool insight = mock(AskInsightTool.class);
        when(insight.configured()).thenReturn(true);
        when(insight.execute(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("模型不可用"));
        List<String> events = run(tools, insight, "高危告警有多少");
        assertTrue(events.contains("error"));
    }

    @Test
    void configuredInsightAnswersWithQueryRows() {
        AskAgentTools tools = continuingTools();
        AskInsightTool insight = mock(AskInsightTool.class);
        when(insight.configured()).thenReturn(true);
        QueryResponse query = new QueryResponse(
                true,
                "ck",
                "direct",
                List.of("ck81"),
                "SELECT 1",
                List.of(new QueryResponse.ColumnMeta("cnt", "bigint")),
                List.of(List.of(3)),
                1,
                4,
                false,
                null);
        when(insight.execute(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new AskInsightTool.Result("共 3 条", query));
        List<String> events = run(tools, insight, "高危告警有多少");
        assertTrue(events.contains("answer"));
    }

    @Test
    void blankInsightAnswerStillEmitsAnswer() {
        AskAgentTools tools = continuingTools();
        AskInsightTool insight = mock(AskInsightTool.class);
        when(insight.configured()).thenReturn(true);
        when(insight.execute(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new AskInsightTool.Result("  ", null));
        List<String> events = run(tools, insight, "高危告警有多少");
        assertTrue(events.contains("answer"));
    }

    @Test
    void tboxFailureContinuesToFailOrAnswer() throws Exception {
        AskAgentTools tools = continuingTools();
        when(tools.executeClassNeighborhood(any())).thenThrow(new IllegalStateException("sparql down"));
        List<String> events = run(tools, unconfiguredInsight(), "高危告警有多少");
        assertTrue(events.contains("node_finish"));
        assertTrue(events.contains("answer") || events.contains("error") || events.contains("clarify"));
    }

    @Test
    void unmappedConceptClarifies() {
        AskAgentTools tools = continuingTools();
        when(tools.executeResolveConceptTables(any())).thenReturn(Map.of(
                "conceptTables", Map.of("Alert", ""),
                "conceptTableDerivation", List.of(),
                "howConceptTables", "lookup",
                "mappedCount", 0L));
        when(tools.listConceptLabels(anyInt())).thenReturn(List.of("告警"));
        List<String> events = run(tools, unconfiguredInsight(), "高危告警有多少");
        assertTrue(events.contains("clarify"));
    }

    @Test
    void unanswerableContextClarifies() {
        AskAgentTools tools = continuingTools();
        when(tools.executeCheckAnswerability(any())).thenReturn(new AnswerabilityChecker.Answerability(
                false, 0.1, OntologyTools.STATUS_OK, List.of("告警"), List.of("缺表"), "请补充实体"));
        List<String> events = run(tools, unconfiguredInsight(), "高危告警有多少");
        assertTrue(events.contains("clarify"));
        assertTrue(events.contains("answerability"));
    }

    private static List<String> run(AskAgentTools tools, AskInsightTool insight, String question) {
        AskDag dag = new AskDag(tools, insight, 0.92);
        List<String> events = new ArrayList<>();
        AskRunRecorder recorder = new AskRunRecorder(
                new AskRequest(question, List.of()), "tester", (event, data) -> events.add(event), 1L);
        dag.run(question, Set.of(), recorder);
        return events;
    }

    private static AskInsightTool unconfiguredInsight() {
        AskInsightTool insight = mock(AskInsightTool.class);
        when(insight.configured()).thenReturn(false);
        return insight;
    }

    private static AskAgentTools continuingTools() {
        AskAgentTools tools = mock(AskAgentTools.class);
        when(tools.executeKnowledge(any(), anyInt(), anyDouble()))
                .thenReturn(new AskAgentTools.KnowledgeResult(List.of(), null, null, null, null, "continue", List.of()));
        when(tools.executeAlignBusinessContext(any(), any())).thenReturn(alertContext());
        when(tools.executeCheckAnswerability(any())).thenReturn(new AnswerabilityChecker.Answerability(
                true, 1.0, OntologyTools.STATUS_OK, List.of("告警"), List.of(), ""));
        when(tools.executeResolveConceptTables(any())).thenReturn(Map.of(
                "conceptTables", Map.of("Alert", "ck81.pangu.alert"),
                "conceptTableDerivation", List.of(Map.of("concept", "Alert", "table", "ck81.pangu.alert")),
                "howConceptTables", "lookup",
                "mappedCount", 1L));
        try {
            when(tools.executeClassNeighborhood(any())).thenReturn(Map.of(
                    "className", "Alert",
                    "sparql", "SELECT ?s WHERE { ?s ?p ?o }",
                    "rows", List.of(Map.of("s", "Alert")),
                    "relations", List.of(),
                    "attributes", List.of()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        when(tools.executeBuildSqlScope(any(), any())).thenReturn(new SqlGuard.Scope(
                Set.of("ck81.pangu.alert"), Map.of("ck81.pangu.alert", "occurTime")));
        when(tools.executeVerifyAskMetadata(any())).thenReturn(new MetadataReport(
                List.of(new TableInfo(
                        "ck81.pangu.alert",
                        "Alert",
                        "occurTime",
                        List.of(new ColumnInfo("id", "bigint")),
                        List.of())),
                List.of(),
                List.of("ck81.pangu.alert")));
        when(tools.listConceptLabels(anyInt())).thenReturn(List.of("告警"));
        return tools;
    }

    private static BusinessContext alertContext() {
        ConceptView alert = new ConceptView(
                "Alert",
                "告警",
                List.of(),
                "",
                null,
                List.of(),
                "ck81.pangu.alert",
                "occurTime",
                true,
                true,
                List.of(),
                List.of(),
                List.of());
        return new BusinessContext(
                OntologyTools.STATUS_OK,
                1.0,
                List.of(new EntityHit("Alert", "concept", "告警", "告警", "label", 1.0)),
                List.of(alert),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }
}
