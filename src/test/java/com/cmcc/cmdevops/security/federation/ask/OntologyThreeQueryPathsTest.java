package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.llm.MemoryLlmSettingsStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyNlQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryBuilderService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryBuilderService.BuilderRequest;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService.SparqlResult;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlGuard;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlTemplates;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex;

class OntologyThreeQueryPathsTest {

    private OntologyStore store;
    private OntologyRepository repository;
    private OntologyQueryService queryService;
    private OntologyTools tools;

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        repository = new OntologyRepository(store);
        queryService = new OntologyQueryService(store, 100);
        tools = new OntologyTools(repository, queryService, 4);

        repository.saveConcept(new Concept("Person", "人", null, List.of(), null, null, null, null, false));
        repository.saveConcept(new Concept("Student", "学生", null, List.of("学员"), "在校学习者",
                "Person", "db.student", null, false));
        repository.saveAttribute(new Attribute(
                "studentId", "学号", null, List.of(), null, "Student", "string", "id", null, true, null));
        repository.saveRelation(new Relation(
                "hasAdvisor", "导师", null, List.of(), null, "Student", "Person", "id", "id", "advises", false, false));
        repository.saveRelation(new Relation(
                "advises", "指导", null, List.of(), null, "Person", "Student", "id", "id", "hasAdvisor", false, false));
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void path1HandwrittenSparqlWithInference() {
        SparqlResult result = queryService.select(OntologySparqlTemplates.classNeighborhood("Student"), true);
        assertFalse(result.columns().isEmpty());
        assertTrue(result.rows().stream().anyMatch(row -> row.toString().contains("hierarchy")
                || row.toString().contains("Person")
                || row.toString().contains("hasAdvisor")
                || row.toString().contains("studentId")));
    }

    @Test
    void path2QueryBuilderNeighborhood() {
        OntologyQueryBuilderService builder = new OntologyQueryBuilderService(queryService, repository);
        var out = builder.buildAndRun(new BuilderRequest("Student", List.of(), List.of(), true, true));
        assertEquals("query-builder", out.path());
        assertTrue(out.sparql().contains("SELECT"));
        assertFalse(out.result().columns().isEmpty());
    }

    @Test
    void path3NlRequiresLlm() {
        LlmClient llm = new LlmClient(new FederationProperties(), new MemoryLlmSettingsStore());
        OntologyTermIndex terms = new OntologyTermIndex(
                new com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder(32),
                null,
                new tools.jackson.databind.ObjectMapper());
        terms.rebuild(repository.snapshot());
        OntologyNlQueryService nl = new OntologyNlQueryService(repository, queryService, terms, llm);
        assertThrows(IllegalStateException.class, () -> nl.ask("学生有哪些属性", true));
    }

    @Test
    void sparqlGuardRejectsUpdates() {
        assertThrows(IllegalArgumentException.class,
                () -> OntologySparqlGuard.requireSafeSelect("INSERT DATA { </a> </b> </c> }"));
    }

    @Test
    void extractSparqlFromFence() {
        String raw = "如下：\n```sparql\nSELECT ?x WHERE { ?x a </Student> }\n```\n";
        assertTrue(OntologyNlQueryService.extractSparql(raw).startsWith("SELECT"));
    }
}
