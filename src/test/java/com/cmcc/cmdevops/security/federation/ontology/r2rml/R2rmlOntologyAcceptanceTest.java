package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.List;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyIndex;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.ForeignKeySnapshot;
import com.cmcc.cmdevops.security.federation.metadata.MemoryMetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

import tools.jackson.databind.ObjectMapper;

class R2rmlOntologyAcceptanceTest {

    private OntologyStore store;
    private OntologyRepository repository;
    private MetadataStore metadata;
    private OntologyTermIndex terms;
    private R2rmlOntologyService service;

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        repository = new OntologyRepository(store);
        metadata = new MetadataStore(new MemoryMetadataStore());
        terms = new OntologyTermIndex(new HashingTermEmbedder(32), null, new ObjectMapper());
        service = new R2rmlOntologyService(metadata, repository, store, terms, new FederationProperties());
        metadata.put(emp());
        metadata.put(dept());
        metadata.put(asset());
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void generateWritesClassesDatatypeAndObjectPropertiesWithCatalogSchemaIris() {
        R2rmlOntologyService.Result result = service.generate(
                new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp", "dept"), "skip", false));
        Snapshot snapshot = repository.snapshot();
        String empClass = R2rmlIri.classIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp");
        String salary = R2rmlIri.datatypePropertyIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp", "salary");
        String deptId = R2rmlIri.datatypePropertyIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp", "dept_id");
        String ref = R2rmlIri.objectPropertyIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp", List.of("dept_id"));

        Concept emp = snapshot.concepts().stream().filter(c -> empClass.equals(c.iri())).findFirst().orElseThrow();
        assertEquals("ck81/pangu/emp", emp.name());
        assertEquals("ck81.pangu.emp", emp.table());

        Attribute salaryAttr = snapshot.attributes().stream().filter(a -> salary.equals(a.iri())).findFirst().orElseThrow();
        assertEquals(empClass, salaryAttr.domain());
        assertEquals("salary", salaryAttr.column());
        Attribute deptIdAttr = snapshot.attributes().stream().filter(a -> deptId.equals(a.iri())).findFirst().orElseThrow();
        assertEquals(empClass, deptIdAttr.domain());
        assertEquals("dept_id", deptIdAttr.column());

        Relation rel = snapshot.relations().stream().filter(r -> ref.equals(r.iri())).findFirst().orElseThrow();
        assertEquals(empClass, rel.domain());
        assertEquals(R2rmlIri.classIri(OntologyVocabulary.SOC, "ck81", "pangu", "dept"), rel.range());
        assertEquals("dept_id", rel.joinFrom());
        assertEquals("id", rel.joinTo());
        assertTrue(result.r2rml().contains("<" + empClass + ">"));
        assertFalse(result.r2rml().contains("soc:ck81/"));
    }

    @Test
    void milvusCountEqualsLexiconAndLabelSearchRecallsIri() {
        service.generate(new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), null, false));
        Snapshot snapshot = repository.snapshot();
        int lexicon = BusinessContextBuilder.lexicon(snapshot).size();
        assertEquals(lexicon, terms.count());
        String empClass = R2rmlIri.classIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp");
        assertTrue(terms.search("emp", 5).stream().anyMatch(hit -> empClass.equals(hit.iri())));
    }

    @Test
    void sameColumnNameOnTwoTablesAreDistinctDatatypeProperties() {
        service.generate(new R2rmlOntologyService.GenerateRequest(
                "ck81", "pangu", List.of("emp", "asset"), null, false));
        Snapshot snapshot = repository.snapshot();
        OntologyIndex index = new OntologyIndex(snapshot);
        List<Attribute> named = snapshot.attributes().stream().filter(a -> "id".equals(a.column())).toList();
        assertEquals(2, named.size());
        assertEquals(2, named.stream().map(Attribute::iri).distinct().count());
        assertEquals(2, index.attributesNamed(named.get(0).name()).size()
                + (named.get(0).name().equals(named.get(1).name()) ? 0 : 1));
        assertTrue(index.attributes.containsKey(named.get(0).iri()));
        assertTrue(index.attributes.containsKey(named.get(1).iri()));
    }

    @Test
    void existingManualClassIsSkippedByDefaultAndOverwriteDoesNotDuplicate() {
        repository.saveConcept(new Concept(
                "Emp", "员工", "Emp", List.of(), null, null, "ck81.pangu.emp", null, false));
        repository.saveAttribute(new Attribute(
                "empSalary", "工资", null, List.of(), null, "Emp", "decimal", "salary", null, false, null));

        R2rmlOntologyService.Result skipped = service.generate(
                new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), "skip", false));
        assertTrue(skipped.diff().items().stream().anyMatch(item -> "skipped".equals(item.op())));
        assertEquals(1, repository.snapshot().concepts().stream()
                .filter(c -> "ck81.pangu.emp".equals(c.table()))
                .count());

        service.generate(new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), "overwrite", false));
        Snapshot after = repository.snapshot();
        assertEquals(1, after.concepts().stream().filter(c -> "ck81.pangu.emp".equals(c.table())).count());
        assertEquals(OntologyVocabulary.iri("Emp"), after.concepts().stream()
                .filter(c -> "ck81.pangu.emp".equals(c.table()))
                .findFirst()
                .orElseThrow()
                .iri());
        long salaryCount = after.attributes().stream()
                .filter(a -> OntologyVocabulary.iri("Emp").equals(a.domain()) && "salary".equals(a.column()))
                .count();
        assertEquals(1, salaryCount);
    }

    @Test
    void slashIriSurvivesTurtleRoundTrip() {
        service.generate(new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), null, false));
        String turtle = repository.turtle();
        String empClass = R2rmlIri.classIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp");
        assertTrue(turtle.contains("<" + empClass + ">"));
        Model model = ModelFactory.createDefaultModel();
        model.read(new StringReader(turtle), null, "TTL");
        assertTrue(model.containsResource(model.getResource(empClass)));
        Snapshot again = repository.snapshot();
        assertTrue(again.concepts().stream().anyMatch(c -> empClass.equals(c.iri())));
    }

    @Test
    void importUsesMappingIrisAndDoesNotRewrite() {
        String classIri = "http://example.org/Employee";
        String r2rml = """
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                <http://example.org/map/emp> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:template "http://example.org/emp/{id}" ; rr:class <%s> ] ;
                  rr:predicateObjectMap [
                    rr:predicate <http://example.org/salary> ;
                    rr:objectMap [ rr:column "salary" ; rr:datatype xsd:decimal ]
                  ] .
                """.formatted(classIri);
        service.importMapping(new R2rmlOntologyService.ImportRequest(r2rml, null, null, "skip"));
        Snapshot snapshot = repository.snapshot();
        assertTrue(snapshot.concepts().stream().anyMatch(c -> classIri.equals(c.iri())));
        assertTrue(snapshot.attributes().stream().anyMatch(a -> "http://example.org/salary".equals(a.iri())));
    }

    @Test
    void foreignKeyColumnStillGetsDatatypePropertyWhenParentOutOfScope() {
        service.generate(new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), null, false));
        Snapshot snapshot = repository.snapshot();
        String deptId = R2rmlIri.datatypePropertyIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp", "dept_id");
        String ref = R2rmlIri.objectPropertyIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp", List.of("dept_id"));
        Attribute attr = snapshot.attributes().stream().filter(a -> deptId.equals(a.iri())).findFirst().orElseThrow();
        assertEquals("dept_id", attr.column());
        assertTrue(snapshot.relations().stream().noneMatch(r -> ref.equals(r.iri())));
        int lexicon = BusinessContextBuilder.lexicon(snapshot).size();
        assertEquals(lexicon, terms.count());
        assertTrue(terms.search("dept_id", 8).stream().anyMatch(hit -> deptId.equals(hit.iri())));
    }

    @Test
    void generateFailsWhenEmbedderMissing() {
        OntologyTermIndex unavailable = new OntologyTermIndex(null, null, new ObjectMapper());
        R2rmlOntologyService broken =
                new R2rmlOntologyService(metadata, repository, store, unavailable, new FederationProperties());
        assertThrows(IllegalStateException.class, () -> broken.generate(
                new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), null, false)));
    }

    private static TableSnapshot emp() {
        TableSnapshot table = table("ck81", "pangu", "emp",
                new ColumnSnapshot("id", "bigint"),
                new ColumnSnapshot("salary", "decimal"),
                new ColumnSnapshot("dept_id", "bigint"));
        table.setPrimaryKey(List.of("id"));
        ForeignKeySnapshot fk = new ForeignKeySnapshot();
        fk.setColumns(List.of("dept_id"));
        fk.setRefCatalog("ck81");
        fk.setRefSchema("pangu");
        fk.setRefTable("dept");
        fk.setRefColumns(List.of("id"));
        table.setForeignKeys(List.of(fk));
        return table;
    }

    private static TableSnapshot dept() {
        TableSnapshot table = table("ck81", "pangu", "dept",
                new ColumnSnapshot("id", "bigint"),
                new ColumnSnapshot("name", "varchar"));
        table.setPrimaryKey(List.of("id"));
        return table;
    }

    private static TableSnapshot asset() {
        TableSnapshot table = table("ck81", "pangu", "asset",
                new ColumnSnapshot("id", "bigint"),
                new ColumnSnapshot("name", "varchar"));
        table.setPrimaryKey(List.of("id"));
        return table;
    }

    private static TableSnapshot table(String catalog, String schema, String name, ColumnSnapshot... columns) {
        TableSnapshot snapshot = new TableSnapshot();
        snapshot.setCatalog(catalog);
        snapshot.setSchema(schema);
        snapshot.setTable(name);
        snapshot.setColumns(List.of(columns));
        return snapshot;
    }
}
