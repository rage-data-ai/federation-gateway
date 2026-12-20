package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledge;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAgentTools;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPrompt;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.model.QueryRequest;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;
import com.cmcc.cmdevops.security.federation.ontology.OntologyFixtures;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.service.QueryService;

import tools.jackson.databind.ObjectMapper;

class AskAgentToolsTest {

    private OntologyStore store;
    private AskAgentTools tools;
    private QueryService sqlService;
    private MetadataStore metadataStore;
    private AskKnowledgeService knowledge;
    private AskPromptService prompts;
    private final List<String> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        OntologyRepository repository = new OntologyRepository(store);
        OntologyFixtures.alertAsset(repository);
        OntologyQueryService queryService = new OntologyQueryService(store, 100);
        OntologyTools ontologyTools = new OntologyTools(repository, queryService, 4);
        sqlService = mock(QueryService.class);
        metadataStore = mock(MetadataStore.class);
        when(metadataStore.find(any())).thenAnswer(inv -> Optional.of(snapshot(inv.getArgument(0))));
        knowledge = mock(AskKnowledgeService.class);
        prompts = mock(AskPromptService.class);
        tools = new AskAgentTools(
                ontologyTools,
                new OntologyEntityViews(queryService),
                queryService,
                sqlService,
                new ObjectMapper(),
                metadataStore,
                new MetadataVerifier(metadataStore::find, table -> {
                }),
                0.5,
                knowledge,
                prompts);
        tools.bind((event, data) -> events.add(event), null);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void knowledgeSearchAndShortCircuit() throws Exception {
        AskKnowledge item = knowledgeItem("共 3 条", "SELECT 1");
        when(knowledge.search(any(), anyInt())).thenReturn(List.of(new AskKnowledgeService.Match(item, 0.99)));
        AskAgentTools.KnowledgeResult result = tools.executeKnowledge("高危告警", 5, 0.92);
        assertEquals("answered", result.outcome());
        assertEquals("共 3 条", result.answer());
        assertTrue(tools.searchKnowledge("高危告警", 0).contains("hits"));
        assertTrue(events.contains("knowledge"));

        when(knowledge.search(any(), anyInt())).thenReturn(List.of(new AskKnowledgeService.Match(
                knowledgeItem("  ", null), 0.99)));
        assertEquals("continue", tools.executeKnowledge("高危告警", 5, 0.92).outcome());
    }

    @Test
    void knowledgeFallsBackWhenStoreMissing() throws Exception {
        AskAgentTools empty = new AskAgentTools(
                mock(OntologyTools.class),
                mock(OntologyEntityViews.class),
                mock(OntologyQueryService.class),
                sqlService,
                new ObjectMapper(),
                metadataStore,
                new MetadataVerifier(metadataStore::find, table -> {
                }),
                0.5,
                null,
                null);
        assertEquals(List.of(), empty.executeSearchKnowledge("q", 3));
        assertTrue(empty.searchKnowledge("q", null).contains("hits"));
        assertTrue(empty.listPrompts().contains("items"));
    }

    @Test
    void ontologyToolsAlignAndNeighborhood() throws Exception {
        assertTrue(tools.alignQuestion("最近一天每个资产名称下有多少条高危告警").contains("status"));
        OntologyTools.BusinessContext context = tools.executeAlignBusinessContext(
                "最近一天每个资产名称下有多少条高危告警", List.of("Alert"));
        assertFalse(context.concepts().isEmpty());
        assertTrue(tools.alignBusinessContext("高危告警", List.of()).contains("concepts"));
        assertTrue(tools.checkAnswerability().contains("answerable"));
        assertTrue(tools.executeAnswerability("今天天气怎么样").gaps() != null);
        assertTrue(tools.resolveConceptTables().contains("conceptTables"));
        assertTrue(tools.buildSqlScope(Map.of("Alert", "ck81.pangu.alert")).contains("tables"));
        assertTrue(tools.verifyAskMetadata().contains("tables"));
        assertTrue(tools.queryClassNeighborhood("Alert").contains("sparql"));
        assertTrue(tools.classNeighborhood("Asset").contains("className"));
        assertTrue(tools.sparqlSelect("SELECT ?s WHERE { ?s a <http://www.w3.org/2002/07/owl#Class> } LIMIT 1")
                .contains("sparql"));
        assertFalse(tools.listConceptLabels(3).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> tools.sparqlSelect("DELETE WHERE { ?s ?p ?o }"));
    }

    @Test
    void verifyMetadataCoversMissingAndLargeTableColumns() throws Exception {
        tools.executeAlignBusinessContext("最近一天每个资产名称下有多少条高危告警", List.of());
        tools.executeBuildSqlScope(tools.executeAlignBusinessContext("告警", List.of()));
        assertTrue(tools.verifyMetadata("").contains("tables"));
        when(metadataStore.find("ck81.pangu.alert")).thenReturn(Optional.empty());
        assertTrue(tools.verifyMetadata("ck81.pangu.alert").contains("元数据中不存在"));
        TableSnapshot missingTime = snapshot("ck81.pangu.alert");
        missingTime.setColumns(List.of(new ColumnSnapshot("id", "bigint")));
        when(metadataStore.find("ck81.pangu.alert")).thenReturn(Optional.of(missingTime));
        assertTrue(tools.verifyMetadata("ck81.pangu.alert").contains("时间列"));
        AskAgentTools noStore = new AskAgentTools(
                mock(OntologyTools.class),
                mock(OntologyEntityViews.class),
                mock(OntologyQueryService.class),
                sqlService,
                new ObjectMapper(),
                null,
                new MetadataVerifier(name -> Optional.empty(), table -> {
                }),
                0.5,
                knowledge,
                prompts);
        OntologyTools.BusinessContext context = tools.executeAlignBusinessContext("资产", List.of());
        noStore.bind((event, data) -> {
        }, context);
        assertTrue(noStore.verifyMetadata("").contains("元数据存储不可用")
                || noStore.verifyMetadata("").contains("没有表映射"));
    }

    @Test
    void readonlySqlGuardsScopeAndEmitsEvents() throws Exception {
        assertTrue(tools.runReadonlySql("SELECT 1").contains("没有本体对齐上下文"));
        OntologyTools.BusinessContext context = tools.executeAlignBusinessContext("资产名称", List.of("Asset"));
        tools.bind((event, data) -> events.add(event), context);
        tools.insightSqlTool(tools.executeBuildSqlScope(context));
        when(sqlService.execute(any(QueryRequest.class))).thenReturn(new QueryResponse(
                true,
                "mysql",
                "direct",
                List.of("mysql70"),
                "SELECT id FROM mysql70.tsoc.asset",
                List.of(new QueryResponse.ColumnMeta("id", "bigint")),
                List.of(List.of(1), List.of(2)),
                2,
                5,
                false,
                null));
        String ok = tools.runReadonlySql("SELECT id FROM mysql70.tsoc.asset");
        assertTrue(ok.contains("rowCount"));
        assertNotNull(tools.lastSqlResult());
        assertTrue(events.contains("sql"));
        String rejected = tools.runReadonlySql("DELETE FROM mysql70.tsoc.asset");
        assertTrue(rejected.startsWith("SQL 失败"));
        when(sqlService.execute(any(QueryRequest.class))).thenThrow(new RuntimeException());
        assertTrue(tools.runReadonlySql("SELECT id FROM mysql70.tsoc.asset").contains("failed"));
        OntologyTools.BusinessContext alert = tools.executeAlignBusinessContext("高危告警", List.of("Alert"));
        tools.bind((event, data) -> events.add(event), alert);
        tools.executeBuildSqlScope(alert);
        when(sqlService.execute(any(QueryRequest.class))).thenReturn(new QueryResponse(
                true, "ck", "direct", List.of("ck81"), "sql", List.of(), previewRows(25), 25, 1, false, null));
        assertTrue(tools.runReadonlySql("SELECT id FROM ck81.pangu.alert WHERE occurTime >= TIMESTAMP '2026-01-01 00:00:00'")
                .contains("preview"));
    }

    @Test
    void listPromptsTruncatesPreview() throws Exception {
        String longText = "x".repeat(140);
        when(prompts.list(null)).thenReturn(List.of(new AskPrompt(
                1L,
                AskPrompt.GLOBAL,
                "",
                longText,
                AskPrompt.ACTIVE,
                AskPrompt.HUMAN,
                1,
                "admin",
                "admin",
                1L,
                1L)));
        String json = tools.listPrompts();
        assertTrue(json.contains("…"));
        assertTrue(events.contains("agent"));
    }

    private static AskKnowledge knowledgeItem(String answer, String sql) {
        return new AskKnowledge(
                7L,
                "高危告警",
                new AskKnowledge.AnswerPair(answer, sql, List.of()),
                Map.of(),
                "run",
                AskKnowledge.KIND_SMART_ASK,
                AskKnowledge.APPROVED,
                "tester",
                "admin",
                "",
                "2026",
                "1.0.0",
                1L,
                1L);
    }

    private static TableSnapshot snapshot(String qualified) {
        String[] parts = String.valueOf(qualified).split("\\.", 3);
        TableSnapshot snap = new TableSnapshot();
        snap.setCatalog(parts.length > 0 ? parts[0] : "c");
        snap.setSchema(parts.length > 1 ? parts[1] : "s");
        snap.setTable(parts.length > 2 ? parts[2] : "t");
        snap.setColumns(List.of(
                new ColumnSnapshot("id", "bigint"),
                new ColumnSnapshot("name", "varchar"),
                new ColumnSnapshot("level", "int"),
                new ColumnSnapshot("occurTime", "timestamp"),
                new ColumnSnapshot("assetId", "bigint")));
        return snap;
    }

    private static List<List<Object>> previewRows(int count) {
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(List.of(i));
        }
        return rows;
    }
}
