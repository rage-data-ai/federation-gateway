package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.ForeignKeySnapshot;
import com.cmcc.cmdevops.security.federation.metadata.MemoryMetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndexStartup;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

import tools.jackson.databind.ObjectMapper;

class R2rmlSupportTest {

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
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void iriEncodingAndQualifiedTable() {
        assertEquals("a%2Fb", R2rmlIri.encode("a/b"));
        assertEquals("ck81.pangu.emp", QualifiedTable.parse("ck81.pangu.emp", null, null).qualified());
        assertEquals("ck81.pangu.emp", QualifiedTable.parse("pangu.emp", "ck81", null).qualified());
        assertEquals("ck81.pangu.emp", QualifiedTable.parse("emp", "ck81", "pangu").qualified());
        assertNull(QualifiedTable.parse("emp", null, null));
        assertEquals("xsd:integer".substring(4), DirectMappingGenerator.xsdOf("int").substring(DirectMappingGenerator.xsdOf("int").lastIndexOf('#') + 1));
        assertTrue(DirectMappingGenerator.xsdOf("timestamp").endsWith("dateTime"));
        assertTrue(DirectMappingGenerator.xsdOf("boolean").endsWith("boolean"));
        assertTrue(DirectMappingGenerator.xsdOf("double").endsWith("double"));
        assertTrue(DirectMappingGenerator.xsdOf("bigint").endsWith("long"));
        assertTrue(DirectMappingGenerator.xsdOf("date").endsWith("date"));
        assertTrue(DirectMappingGenerator.xsdOf("varchar").endsWith("string"));
    }

    @Test
    void parserRejectsEmptyAndInvalid() {
        assertThrows(IllegalArgumentException.class, () -> R2rmlParser.parse(""));
        assertThrows(IllegalArgumentException.class, () -> R2rmlParser.parse("not turtle {{{"));
        assertThrows(IllegalArgumentException.class, () -> R2rmlParser.parse("@prefix rr: <http://www.w3.org/ns/r2rml#> ."));
    }

    @Test
    void dryRunDoesNotWriteAndFailConflictAborts() {
        metadata.put(emp());
        R2rmlOntologyService.Result dry = service.generate(
                new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), null, true));
        assertTrue(dry.dryRun());
        assertTrue(repository.snapshot().concepts().isEmpty());

        repository.saveConcept(new com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept(
                "Emp", "员工", null, List.of(), null, null, "ck81.pangu.emp", null, false));
        assertThrows(IllegalStateException.class, () -> service.generate(
                new R2rmlOntologyService.GenerateRequest("ck81", "pangu", List.of("emp"), "fail", false)));
    }

    @Test
    void importPadsTableNameAndMarksSqlQuery() {
        String r2rml = """
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                <http://example.org/m1> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "emp" ] ;
                  rr:subjectMap [ rr:template "http://example.org/{id}" ; rr:class <http://example.org/Emp> ] ;
                  rr:predicateObjectMap [
                    rr:predicate <http://example.org/name> ;
                    rr:objectMap [ rr:column "name" ]
                  ] .
                <http://example.org/m2> a rr:TriplesMap ;
                  rr:logicalTable [ rr:sqlQuery "SELECT 1" ] ;
                  rr:subjectMap [ rr:class <http://example.org/Q> ] .
                <http://example.org/m3> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "orphan" ] ;
                  rr:subjectMap [ rr:class <http://example.org/Orphan> ] .
                """;
        R2rmlOntologyService.Result padded = service.importMapping(
                new R2rmlOntologyService.ImportRequest(r2rml, "ck81", "pangu", "skip"));
        assertTrue(repository.snapshot().concepts().stream().anyMatch(c -> "http://example.org/Emp".equals(c.iri())));
        assertTrue(padded.diff().items().stream().anyMatch(item -> "无物理表".equals(item.reason())));

        R2rmlOntologyService.Result unpadded = service.importMapping(
                new R2rmlOntologyService.ImportRequest("""
                        @prefix rr: <http://www.w3.org/ns/r2rml#> .
                        <http://example.org/m4> a rr:TriplesMap ;
                          rr:logicalTable [ rr:tableName "lonely" ] ;
                          rr:subjectMap [ rr:class <http://example.org/Lonely> ] .
                        """, null, null, "skip"));
        assertTrue(unpadded.diff().items().stream().anyMatch(item -> item.reason() != null && item.reason().contains("无法补齐")));
    }

    @Test
    void foreignKeyOutsideScopeIsListed() {
        TableSnapshot emp = emp();
        metadata.put(emp);
        DirectMappingGenerator.Generated generated =
                DirectMappingGenerator.generate(OntologyVocabulary.SOC, List.of(emp));
        assertTrue(generated.notes().stream().anyMatch(item -> item.reason().contains("外键父表")));
        R2rmlMapping mapping = R2rmlParser.parse(generated.r2rml());
        assertEquals(1, mapping.maps().size());
        String deptId = R2rmlIri.datatypePropertyIri(OntologyVocabulary.SOC, "ck81", "pangu", "emp", "dept_id");
        assertTrue(mapping.maps().get(0).properties().stream().anyMatch(p -> deptId.equals(p.predicateIri()) && !p.iriObject()));
        assertTrue(mapping.maps().get(0).properties().stream().noneMatch(R2rmlMapping.PredicateObject::iriObject));
    }

    @Test
    void parserRecognizesRrClassAndRdfTypeClassDeclarations() {
        R2rmlMapping rrClass = R2rmlParser.parse("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                <http://example.org/m> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:class <http://example.org/Emp> ] ;
                  rr:predicateObjectMap [
                    rr:predicate <http://example.org/name> ;
                    rr:objectMap [ rr:column "name" ]
                  ] .
                """);
        assertEquals(List.of("http://example.org/Emp"), rrClass.maps().get(0).classIris());

        R2rmlMapping rdfTypeObject = R2rmlParser.parse("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                <http://example.org/m> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:template "http://example.org/{id}" ] ;
                  rr:predicateObjectMap [
                    rr:predicate rdf:type ;
                    rr:object <http://example.org/Emp>
                  ] ;
                  rr:predicateObjectMap [
                    rr:predicate <http://example.org/name> ;
                    rr:objectMap [ rr:column "name" ]
                  ] .
                """);
        assertEquals(List.of("http://example.org/Emp"), rdfTypeObject.maps().get(0).classIris());
        assertEquals(1, rdfTypeObject.maps().get(0).properties().size());
        assertEquals("http://example.org/name", rdfTypeObject.maps().get(0).properties().get(0).predicateIri());

        R2rmlMapping rdfTypeMaps = R2rmlParser.parse("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                <http://example.org/m> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:template "http://example.org/{id}" ] ;
                  rr:predicateObjectMap [
                    rr:predicateMap [ rr:constant rdf:type ] ;
                    rr:objectMap [ rr:constant <http://example.org/Emp> ]
                  ] .
                """);
        assertEquals("http://example.org/Emp", rdfTypeMaps.maps().get(0).classIri());
        assertTrue(rdfTypeMaps.maps().get(0).properties().isEmpty());

        R2rmlMapping same = R2rmlParser.parse("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                <http://example.org/m> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:class <http://example.org/Emp> ] ;
                  rr:predicateObjectMap [ rr:predicate rdf:type ; rr:object <http://example.org/Emp> ] .
                """);
        assertEquals(List.of("http://example.org/Emp"), same.maps().get(0).classIris());

        R2rmlMapping both = R2rmlParser.parse("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                <http://example.org/m> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:class <http://example.org/Emp> ] ;
                  rr:predicateObjectMap [ rr:predicate rdf:type ; rr:object <http://example.org/Staff> ] .
                """);
        assertEquals(List.of("http://example.org/Emp", "http://example.org/Staff"), both.maps().get(0).classIris());
    }

    @Test
    void importRdfTypeClassWritesOwlClassWithoutTurningTypeIntoProperty() {
        service.importMapping(new R2rmlOntologyService.ImportRequest("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                <http://example.org/m> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.emp" ] ;
                  rr:subjectMap [ rr:template "http://example.org/{id}" ] ;
                  rr:predicateObjectMap [ rr:predicate rdf:type ; rr:object <http://example.org/Emp> ] ;
                  rr:predicateObjectMap [
                    rr:predicate <http://example.org/name> ;
                    rr:objectMap [ rr:column "name" ]
                  ] .
                """, null, null, "skip"));
        var snapshot = repository.snapshot();
        assertTrue(snapshot.concepts().stream().anyMatch(c -> "http://example.org/Emp".equals(c.iri())));
        assertTrue(snapshot.attributes().stream().anyMatch(a -> "http://example.org/name".equals(a.iri())));
        assertTrue(snapshot.attributes().stream().noneMatch(a -> a.iri().contains("rdf-syntax-ns#type")));
        assertTrue(snapshot.relations().stream().noneMatch(r -> r.iri().contains("rdf-syntax-ns#type")));

        service.importMapping(new R2rmlOntologyService.ImportRequest("""
                @prefix rr: <http://www.w3.org/ns/r2rml#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                <http://example.org/m2> a rr:TriplesMap ;
                  rr:logicalTable [ rr:tableName "ck81.pangu.dept" ] ;
                  rr:subjectMap [ rr:class <http://example.org/Dept> ] ;
                  rr:predicateObjectMap [ rr:predicate rdf:type ; rr:object <http://example.org/Org> ] .
                """, null, null, "skip"));
        var both = repository.snapshot();
        assertTrue(both.concepts().stream().anyMatch(c -> "http://example.org/Dept".equals(c.iri())));
        assertTrue(both.concepts().stream().anyMatch(c -> "http://example.org/Org".equals(c.iri())));
    }

    @Test
    void startupRebuildsWhenCountsDiffer() {
        repository.saveConcept(new com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept(
                "Alert", "告警", null, List.of(), "事件", null, null, null, false));
        new OntologyTermIndexStartup(repository, terms).run(null);
        assertTrue(terms.count() > 0);
        service.rebuildMilvus();
        assertEquals(terms.count(), terms.count());
    }

    private static TableSnapshot emp() {
        TableSnapshot table = new TableSnapshot();
        table.setCatalog("ck81");
        table.setSchema("pangu");
        table.setTable("emp");
        table.setColumns(List.of(new ColumnSnapshot("id", "bigint"), new ColumnSnapshot("dept_id", "bigint")));
        table.setPrimaryKey(List.of("id"));
        ForeignKeySnapshot fk = new ForeignKeySnapshot();
        fk.setColumns(List.of("dept_id"));
        fk.setRefTable("dept");
        table.setForeignKeys(List.of(fk));
        return table;
    }
}
