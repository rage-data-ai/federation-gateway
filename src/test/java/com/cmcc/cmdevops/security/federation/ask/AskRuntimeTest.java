package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.feedback.AskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRun;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledge;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.ask.runtime.AgentScopeModelFactory;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskRuntime;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.MemoryLlmSettingsStore;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyFixtures;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import tools.jackson.databind.ObjectMapper;

class AskRuntimeTest {

    private OntologyStore store;
    private AskRuntime runtime;
    private AskFeedbackStore feedbackStore;
    private AskKnowledgeService knowledge;
    private MetadataStore metadataStore;
    private final List<String> events = new ArrayList<>();
    private final List<AskRun> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        OntologyRepository repository = new OntologyRepository(store);
        OntologyFixtures.alertAsset(repository);
        OntologyQueryService queryService = new OntologyQueryService(store, 100);
        OntologyTools tools = new OntologyTools(repository, queryService, 4);
        FederationProperties properties = new FederationProperties();
        properties.getLlm().setApiKey("");
        properties.getLlm().setModel("qwen-plus");
        AgentScopeModelFactory models = new AgentScopeModelFactory(properties, new MemoryLlmSettingsStore());
        feedbackStore = mock(AskFeedbackStore.class);
        doAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return null;
        }).when(feedbackStore).saveRun(any());
        metadataStore = mock(MetadataStore.class);
        when(metadataStore.find(any())).thenAnswer(inv -> Optional.of(snapshot(inv.getArgument(0))));
        MetadataVerifier verifier = new MetadataVerifier(metadataStore::find, table -> {
        });
        knowledge = mock(AskKnowledgeService.class);
        when(knowledge.search(any(), anyInt())).thenReturn(List.of());
        AskPromptService prompts = mock(AskPromptService.class);
        when(prompts.compose(any())).thenAnswer(inv -> inv.getArgument(0));
        runtime = new AskRuntime(
                tools,
                queryService,
                mock(QueryService.class),
                models,
                properties,
                new ObjectMapper(),
                feedbackStore,
                metadataStore,
                verifier,
                knowledge,
                prompts);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void dagEmitsOntologyMetadataThenPartialAnswerWithoutLlm() {
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(new AskRequest("最近一天每个资产名称下有多少条高危告警", List.of()), listener);
        assertTrue(events.contains("run"));
        assertTrue(events.contains("stage"));
        assertTrue(events.contains("node_start"));
        assertTrue(events.contains("node_finish"));
        assertTrue(events.contains("align") || events.contains("clarify"));
        assertTrue(events.contains("align"));
        assertTrue(events.contains("ontology"));
        assertTrue(events.contains("tbox") || events.contains("clarify"));
        assertTrue(events.contains("metadata") || events.contains("clarify") || events.contains("error"));
        assertTrue(events.contains("answer") || events.contains("clarify") || events.contains("error"));
        verify(feedbackStore).saveRun(any());
        assertEquals(1, saved.size());
        assertTrue(saved.get(0).conversationId() != null && !saved.get(0).conversationId().isBlank());
    }

    @Test
    void unmatchedQuestionClarifies() {
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(new AskRequest("今天天气怎么样", List.of()), listener);
        assertTrue(events.contains("clarify"));
        assertTrue(saved.get(0).status() != null);
    }

    @Test
    void selectedEntitiesResumeSkipsKnowledge() {
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(
                new AskRequest(
                        "最近一天每个资产名称下有多少条高危告警",
                        List.of(),
                        null,
                        null,
                        List.of("Alert")),
                listener);
        assertTrue(events.contains("align"));
        assertTrue(events.contains("node_start"));
        assertFalse(events.contains("knowledge"));
    }

    @Test
    void knowledgeHitShortCircuitsAnswer() {
        var knowledgeItem = new AskKnowledge(
                7L,
                "最近一天每个资产名称下有多少条高危告警",
                new AskKnowledge.AnswerPair("共 3 条", "SELECT 1", List.of()),
                Map.of(),
                "run",
                AskKnowledge.KIND_SMART_ASK,
                AskKnowledge.APPROVED,
                "demo",
                "admin",
                "",
                "2026",
                "1.0.0",
                1L,
                1L);
        when(knowledge.search(any(), anyInt()))
                .thenReturn(List.of(new AskKnowledgeService.Match(knowledgeItem, 0.99)));
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(new AskRequest("最近一天每个资产名称下有多少条高危告警", List.of()), listener);
        assertTrue(events.contains("knowledge"));
        assertTrue(events.contains("answer"));
        assertEquals("answered", saved.get(0).status());
    }

    @Test
    void missingMetadataFails() {
        when(metadataStore.find(any())).thenReturn(Optional.empty());
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(new AskRequest("最近一天每个资产名称下有多少条高危告警", List.of()), listener);
        assertTrue(events.contains("error"));
        assertEquals("error", saved.get(0).status());
    }

    @Test
    void dagNodeEventsCarryDeclaredParams() {
        List<Object> starts = new ArrayList<>();
        AskListener listener = (event, data) -> {
            events.add(event);
            if ("node_start".equals(event)) {
                starts.add(data);
            }
        };
        runtime.ask(new AskRequest("最近一天每个资产名称下有多少条高危告警", List.of()), listener);
        assertTrue(starts.stream().anyMatch(item -> item instanceof java.util.Map<?, ?> map
                && map.get("inputParams") instanceof List<?> params
                && !params.isEmpty()));
    }

    @Test
    void blankQuestionThrows() {
        assertThrows(
                IllegalArgumentException.class,
                () -> runtime.ask(new AskRequest("  ", List.of()), (e, d) -> {
                }));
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
}
