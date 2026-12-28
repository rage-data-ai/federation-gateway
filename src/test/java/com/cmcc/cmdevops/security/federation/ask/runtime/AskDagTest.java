package com.cmcc.cmdevops.security.federation.ask.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker.Answerability;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.TableInfo;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.AxiomView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.EntityHit;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRun;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.feedback.MemoryAskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskDag;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;

/** 执行真实 StateGraph，只替代外部工具。 */
class AskDagTest {
    private static final String QUESTION = "顾客统计\n统计活跃人数";
    private static final String TABLE = "mysql.shop.customer";
    private static final String REVIEW_SQL = "SELECT count(*) FROM " + TABLE
            + " WHERE created_at > CURRENT_TIMESTAMP - INTERVAL '1' DAY";
    private static final List<Map<String, Object>> EXAMPLES = List.of(Map.of("sql", "SELECT count(*) FROM " + TABLE));
    private final AskInsightTool insight = mock(AskInsightTool.class);
    private final AskAlignmentReview review = mock(AskAlignmentReview.class);
    private final AskAgentTools tools = mock(AskAgentTools.class);
    private final AskDag dag = new AskDag(insight, review, 0.92);
    private final MemoryAskFeedbackStore store = new MemoryAskFeedbackStore();
    private final List<String> nodes = new ArrayList<>();
    private final AskRequest initial = new AskRequest(QUESTION, List.of(), "chat");

    private AskRun run(AskRequest request) {
        AskResume resume = AskResume.resolve(request, "alice", store);
        AskRunRecorder recorder = new AskRunRecorder(request, "alice", (event, data) -> {
            if ("node_finish".equals(event)) {
                nodes.add((String) ((Map<?, ?>) data).get("nodeId"));
            }
        }, 0);
        recorder.setFewShotExamples(resume.fewShotExamples());
        recorder.emit("run", Map.of("selectedEntities", resume.selectedEntities()));
        var reply = dag.run(QUESTION, resume, request.resumeRunId() != null, tools, recorder);
        recorder.recordTerminal(reply.event(), reply.payload());
        AskRun run = recorder.toRun(1);
        store.saveRun(run);
        return run;
    }

    @Test
    void greetingGuidesTheUserWithoutClarifyingBusinessObjects() {
        when(tools.listConcepts()).thenReturn(List.of(
                new OntologyTools.ConceptSummary("ParserGroup", "解析器组信息", List.of(), "mysql81.tsoc.parser_group")));
        AskRequest greeting = new AskRequest("你好", List.of(), "chat");
        AskResume resume = AskResume.resolve(greeting, "alice", store);
        AskRunRecorder recorder = new AskRunRecorder(greeting, "alice", (event, data) -> {
            if ("node_finish".equals(event)) {
                nodes.add((String) ((Map<?, ?>) data).get("nodeId"));
            }
        }, 0);
        var reply = dag.run("你好", resume, false, tools, recorder);
        recorder.recordTerminal(reply.event(), reply.payload());
        AskRun run = recorder.toRun(1);
        assertEquals(AskRun.ANSWERED, run.status());
        assertTrue(run.answer().contains("智能问数"));
        assertTrue(run.answer().contains("解析器组信息有多少？"));
        assertEquals(List.of("knowledge"), nodes);
        verify(tools, never()).executeKnowledge(anyString(), anyInt(), anyDouble());
        verify(tools, never()).executeAlignBusinessContext(anyString(), any());
        verifyNoInteractions(insight);
    }

    @Test
    void unmatchedSmallTalkGuidesInsteadOfListingConcepts() {
        when(tools.executeKnowledge(eq("随便聊聊"), anyInt(), anyDouble())).thenReturn(
                new AskAgentTools.KnowledgeResult(List.of(), null, null, null, null, "continue", List.of()));
        when(tools.executeAlignBusinessContext("随便聊聊", List.of())).thenReturn(
                new BusinessContext(OntologyTools.STATUS_NO_MATCH, 0, List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of()));
        when(tools.listConcepts()).thenReturn(List.of(
                new OntologyTools.ConceptSummary("ParserGroup", "解析器组信息", List.of(), "mysql81.tsoc.parser_group")));
        AskRequest request = new AskRequest("随便聊聊", List.of(), "chat");
        AskResume resume = AskResume.resolve(request, "alice", store);
        AskRunRecorder recorder = new AskRunRecorder(request, "alice", (event, data) -> {
        }, 0);
        var reply = dag.run("随便聊聊", resume, false, tools, recorder);
        recorder.recordTerminal(reply.event(), reply.payload());
        AskRun run = recorder.toRun(1);
        assertEquals(AskRun.ANSWERED, run.status());
        assertTrue(run.answer().contains("解析器组信息有多少？"));
        verify(tools, never()).executeCheckAnswerability(any());
        verify(tools, never()).executeAlignmentReview(any(), anyString());
        verifyNoInteractions(insight);
    }

    @Test
    void knowledgeShortCircuitsAndFailureNeverFallsThrough() {
        when(tools.executeKnowledge(eq(QUESTION), anyInt(), anyDouble()))
                .thenReturn(new AskAgentTools.KnowledgeResult(List.of(), 1d, 1L, "命中", null, "answered", List.of()))
                .thenThrow(new IllegalStateException("internal"));
        assertEquals("命中", run(initial).answer());
        assertEquals("知识检索执行失败，请检查配置或重试", run(initial).error());
        assertEquals(List.of("knowledge", "knowledge"), nodes);
        verifyNoInteractions(insight);
    }

    @Test
    void choicesAndExamplesSurviveMultipleDecisionsAndChangedDefinitions() throws Exception {
        setup();
        when(tools.executeAlignBusinessContext(QUESTION, List.of())).thenReturn(context(true, "原口径"));
        when(tools.executeAlignBusinessContext(QUESTION, List.of("Shop")))
                .thenReturn(context(false, "原口径"), context(false, "新口径"));
        AskRun choice = run(initial);
        assertEquals(AskRun.CLARIFY, choice.status());
        AskRequest select = new AskRequest(QUESTION, List.of(), "chat", null, List.of("Shop"), choice.id(), false);
        assertThrows(IllegalArgumentException.class, () -> AskResume.resolve(select, "bob", store));
        assertThrows(IllegalArgumentException.class, () -> run(
                new AskRequest(QUESTION, List.of(), "chat", null, List.of("Other"), choice.id(), false)));
        AskRun confirm = run(select);
        assertThrows(IllegalArgumentException.class, () -> run(select));
        AskRun changed = run(confirm(confirm));
        assertEquals(AskRun.CLARIFY, changed.status());
        assertTrue(changed.evidence().get("clarify").toString().contains("新口径"));
        verifyNoInteractions(insight);
        assertEquals("结果", run(confirm(changed)).answer());
        verify(tools).executeKnowledge(eq(QUESTION), anyInt(), anyDouble());
        verify(tools, never()).executeAlignmentReview(any(), anyString());
        verify(insight).execute(eq(QUESTION), any(), any(), any(), anyString(), eq(tools), eq(EXAMPLES), isNull(), any());
    }

    @Test
    void fullPathVerifiesMappedTablesAndPreservesLargeTableScope() {
        setup();
        assertEquals("结果", run(initial).answer());
        assertEquals(List.of("knowledge", "ontology_align", "check_answerability", "metadata", "insight"), nodes);
        verify(insight).execute(eq(QUESTION), any(),
                argThat(scope -> scope.tables().contains(TABLE)
                        && "created_at".equals(scope.largeTables().get(TABLE))),
                any(), anyString(), eq(tools), eq(EXAMPLES), isNull(), any());
        verify(tools, never()).executeAlignmentReview(any(), anyString());
    }

    @Test
    void reviewRecoversUnmatchedDataQuestionAndStillRequiresSuccessfulQuery() {
        setupUnmatched();
        var recovered = context(false, null);
        when(tools.executeAlignmentReview(review, QUESTION))
                .thenReturn(new AskAlignmentReview.Result(AskAlignmentReview.Status.MATCHED, recovered, REVIEW_SQL));
        when(insight.execute(eq(QUESTION), eq(recovered), any(), any(), anyString(), eq(tools), eq(EXAMPLES),
                eq(REVIEW_SQL), any())).thenReturn(
                        new AskInsightTool.Result("查询结果", new QueryResponse(true, "DIRECT", null, List.of(),
                                null, List.of(), List.of(), 0, 0, false, null)),
                        new AskInsightTool.Result("无查询结果的回答", null));
        assertEquals("查询结果", run(initial).answer());
        assertEquals(List.of("knowledge", "ontology_align", "alignment_review", "check_answerability", "metadata", "insight"), nodes);
        assertEquals(AskRun.ERROR, run(initial).status());
    }

    @Test
    void unsuccessfulReviewClarifiesWithoutCallingAnalysis() {
        setupUnmatched();
        when(tools.executeAlignmentReview(review, QUESTION)).thenReturn(
                AskAlignmentReview.Result.stopped(AskAlignmentReview.Status.NO_CANDIDATE),
                AskAlignmentReview.Result.stopped(AskAlignmentReview.Status.UNVERIFIED),
                AskAlignmentReview.Result.stopped(AskAlignmentReview.Status.UNAVAILABLE));
        assertClarifiesAfterReview("无法确定匹配的业务对象");
        assertClarifiesAfterReview("SQL 校验未通过");
        assertClarifiesAfterReview("暂时无法完成模型复核");
        verify(tools, never()).executeCheckAnswerability(any());
        verifyNoInteractions(insight);
    }

    private void assertClarifiesAfterReview(String expectedMessage) {
        var run = run(initial);
        assertEquals(AskRun.CLARIFY, run.status());
        assertTrue(run.evidence().get("clarify").toString().contains(expectedMessage));
        assertEquals("alignment_review", nodes.getLast());
    }

    private void setupUnmatched() {
        setup();
        when(tools.executeAlignBusinessContext(QUESTION, List.of())).thenReturn(
                new BusinessContext(OntologyTools.STATUS_NO_MATCH, 0, List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of()));
    }

    @Test
    void missingMappingDoesNotFetchMetadataOrRunAnalysis() {
        setup();
        when(tools.executeAlignBusinessContext(QUESTION, List.of())).thenReturn(context(false, null, null));
        assertEquals(AskRun.CLARIFY, run(initial).status());
        assertEquals("metadata", nodes.getLast());
        verify(tools, never()).executeVerifyAskMetadata(any());
        verifyNoInteractions(insight);
    }

    @Test
    void unverifiedTablesAndMetadataErrorsBlockAnalysis() {
        setup();
        when(tools.executeVerifyAskMetadata(any()))
                .thenReturn(new MetadataReport(List.of(), List.of("缺列"), List.of()))
                .thenReturn(new MetadataReport(List.of(), List.of(), List.of()))
                .thenThrow(new IllegalStateException("internal"));
        assertEquals(AskRun.CLARIFY, run(initial).status());
        assertEquals(AskRun.CLARIFY, run(initial).status());
        assertEquals(AskRun.ERROR, run(initial).status());
        assertEquals("metadata", nodes.getLast());
        verifyNoInteractions(insight);
    }

    private AskRequest confirm(AskRun parent) {
        return new AskRequest(QUESTION, List.of(), "chat", null, List.of(), parent.id(), true);
    }

    private void setup() {
        when(tools.executeKnowledge(eq(QUESTION), anyInt(), anyDouble())).thenReturn(
                new AskAgentTools.KnowledgeResult(List.of(), null, null, null, null, "continue", EXAMPLES));
        when(tools.executeAlignBusinessContext(QUESTION, List.of())).thenReturn(context(false, null));
        when(tools.executeCheckAnswerability(any())).thenReturn(
                new Answerability(true, 1, "ok", List.of(), List.of(), "继续"));
        var table = new TableInfo(TABLE, "Shop", "created_at", List.of(), List.of("id"));
        when(tools.executeVerifyAskMetadata(any())).thenReturn(new MetadataReport(List.of(table), List.of(), List.of()));
        when(insight.configured()).thenReturn(true);
        when(insight.execute(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new AskInsightTool.Result("结果", null));
    }

    private BusinessContext context(boolean ambiguous, String definition) {
        return context(ambiguous, definition, TABLE);
    }

    private BusinessContext context(boolean ambiguous, String definition, String table) {
        var shop = new EntityHit("Shop", "concept", "门店", "顾客", "alias", 1);
        var online = new EntityHit("Web", "concept", "线上", "顾客", "alias", 1);
        var concept = new ConceptView("Shop", "门店", List.of(), null, null, List.of(), table,
                "created_at", true, true, List.of(), List.of(), List.of());
        var axiom = new AxiomView("Active", "活跃", List.of(), null, "Shop", TABLE,
                List.of(), null, definition, "count(*)", false);
        return new BusinessContext(ambiguous ? OntologyTools.STATUS_AMBIGUOUS : OntologyTools.STATUS_OK, 1,
                ambiguous ? List.of(shop, online) : List.of(shop), List.of(concept), List.of(), List.of(),
                definition == null ? List.of() : List.of(axiom), List.of(), List.of(), List.of(), List.of());
    }
}
