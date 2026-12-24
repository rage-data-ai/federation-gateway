package com.cmcc.cmdevops.security.federation.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;

import tools.jackson.databind.ObjectMapper;

class OntologyNlQueryVoiceboxTest {

    private OntologyStore store;
    private OntologyRepository repository;
    private OntologyQueryService queryService;
    private OntologyTermIndex terms;

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        repository = new OntologyRepository(store);
        queryService = new OntologyQueryService(store, 100);
        terms = new OntologyTermIndex(new HashingTermEmbedder(32), null, new ObjectMapper());
        repository.saveConcept(new Concept("Student", "学生", "Student", List.of("学员"), "在校学习者",
                null, "db.student", null, false));
        repository.saveAttribute(new Attribute(
                "studentId", "学号", null, List.of(), null, "Student", "string", "id", null, true, null));
        terms.rebuild(repository.snapshot());
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void returnsSparqlConceptsAndLinkedIris() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.status()).thenReturn(Map.of("configured", true));
        when(llm.complete(anyString(), anyString())).thenReturn("[\"学生\"]", """
                SELECT ?p WHERE { ?p a <http://www.w3.org/2002/07/owl#DatatypeProperty> }
                """);
        OntologyNlQueryService nl = new OntologyNlQueryService(repository, queryService, terms, llm);
        var out = nl.ask("学生有哪些属性", true);
        assertEquals("nl-voicebox", out.path());
        assertTrue(out.sparql().toUpperCase().contains("SELECT"));
        assertFalse(out.concepts().isEmpty());
        assertFalse(out.linkedIris().isEmpty());
        assertTrue(out.result() != null);
    }

    @Test
    void llmUnavailableReturnsError() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.status()).thenReturn(Map.of("configured", false));
        OntologyNlQueryService nl = new OntologyNlQueryService(repository, queryService, terms, llm);
        assertThrows(IllegalStateException.class, () -> nl.ask("学生有哪些属性", true));
    }

    @Test
    void unlinkableConceptsReturnEmptyTableWithWarning() {
        OntologyStore emptyStore = OntologyStore.inMemory();
        try {
            OntologyRepository empty = new OntologyRepository(emptyStore);
            OntologyTermIndex emptyTerms = new OntologyTermIndex(new HashingTermEmbedder(32), null, new ObjectMapper());
            emptyTerms.rebuild(empty.snapshot());
            LlmClient llm = mock(LlmClient.class);
            when(llm.status()).thenReturn(Map.of("configured", true));
            when(llm.complete(anyString(), anyString())).thenReturn("[\"完全不存在的概念xyz\"]");
            OntologyNlQueryService nl = new OntologyNlQueryService(
                    empty, new OntologyQueryService(emptyStore, 100), emptyTerms, llm);
            var out = nl.ask("完全不存在的概念xyz", true);
            assertTrue(out.result().rows().isEmpty());
            assertFalse(out.warnings().isEmpty());
        } finally {
            emptyStore.close();
        }
    }
}
