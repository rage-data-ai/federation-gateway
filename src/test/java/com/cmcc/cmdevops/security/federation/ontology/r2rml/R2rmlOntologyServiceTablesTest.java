package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.vocabulary.RDFS;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.ForeignKeySnapshot;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.r2rml.R2rmlTboxWriter.OnConflict;

class R2rmlOntologyServiceTablesTest {

    @Test
    void laterImportIncludesAlreadyMappedTablesFromTheSameSubject() {
        TableSnapshot logField = table("log_field", "id", "enname", "dicttype");
        TableSnapshot sysDict = table("sys_dict", "id", "fieldenname", "dictcode");
        Concept mapped = new Concept(
                "mysql81/tsoc/log_field", null, null, List.of(), null, null,
                "mysql81.tsoc.log_field", null, false, "tsoc", false, null);

        List<TableSnapshot> mapping = R2rmlOntologyService.withMappedTables(
                List.of(sysDict),
                List.of(logField, sysDict),
                List.of(mapped),
                "mysql81",
                "tsoc",
                "tsoc");

        assertEquals(List.of("sys_dict", "log_field"), mapping.stream().map(TableSnapshot::getTable).toList());
    }

    @Test
    void laterImportDoesNotPullTablesFromAnotherSubject() {
        TableSnapshot logField = table("log_field", "id", "enname");
        TableSnapshot sysDict = table("sys_dict", "id", "fieldenname");
        Concept other = new Concept(
                "mysql81/tsoc/log_field", null, null, List.of(), null, null,
                "mysql81.tsoc.log_field", null, false, "other", false, null);

        List<TableSnapshot> mapping = R2rmlOntologyService.withMappedTables(
                List.of(sysDict),
                List.of(logField, sysDict),
                List.of(other),
                "mysql81",
                "tsoc",
                "tsoc");

        assertEquals(List.of("sys_dict"), mapping.stream().map(TableSnapshot::getTable).toList());
    }

    @Test
    void inferFindsJoinsOnlyWhenPreviouslyMappedTablesArePresent() {
        TableSnapshot logField = table("log_field", "id", "enname", "dicttype", "tenant_id");
        TableSnapshot sysDict = table("sys_dict", "id", "preid", "fieldenname", "dictcode", "tenant_id");

        LogicalForeignKeyInferrer.infer(List.of(copy(sysDict)));
        assertTrue(sysDict.getForeignKeys() == null || sysDict.getForeignKeys().isEmpty()
                || sysDict.getForeignKeys().stream().noneMatch(fk -> "log_field".equalsIgnoreCase(fk.getRefTable())));

        TableSnapshot dict = copy(sysDict);
        TableSnapshot field = copy(logField);
        LogicalForeignKeyInferrer.infer(List.of(dict, field));
        assertTrue(dict.getForeignKeys().stream().anyMatch(fk ->
                fk.getColumns().stream().anyMatch("fieldenname"::equalsIgnoreCase)
                        && "log_field".equalsIgnoreCase(fk.getRefTable())));
        assertTrue(crossJoin(dict, field, "dictcode", "dicttype")
                || crossJoin(field, dict, "dicttype", "dictcode"));
    }

    @Test
    void referenceTablesKeepTheirDefinitionsAndCanJoinInBothDirectionsUnderEveryConflictPolicy() {
        String base = "https://example.test/ontology#";
        String oldClass = R2rmlIri.classIri(base, "mysql81", "tsoc", "old_table");
        String newClass = R2rmlIri.classIri(base, "mysql81", "tsoc", "new_table");
        TableSnapshot oldTable = table("old_table", "id", "new_id");
        TableSnapshot newTable = table("new_table", "id", "old_id");
        oldTable.setForeignKeys(List.of(foreignKey("new_id", "new_table")));
        newTable.setForeignKeys(List.of(foreignKey("old_id", "old_table")));
        var mapping = R2rmlParser.parse(DirectMappingGenerator.generate(base, List.of(newTable, oldTable)).r2rml());
        var existing = new Snapshot(List.of(new Concept("Old", "原有业务名", null, List.of(), null, null,
                oldTable.key(), null, false, "tsoc", true, oldClass)), List.of(), List.of(), List.of(), List.of());

        for (OnConflict policy : OnConflict.values()) {
            var model = ModelFactory.createDefaultModel();
            var oldResource = model.createResource(oldClass).addProperty(RDFS.label, "原有业务名");
            try {
                var plan = R2rmlTboxWriter.apply(model, existing, mapping, "mysql81", "tsoc", policy, base, Set.of(oldTable.key()));
                assertFalse(plan.failed(), policy.name());
                assertEquals("原有业务名", oldResource.getProperty(RDFS.label).getString());
                String oldColumn = R2rmlIri.datatypePropertyIri(base, "mysql81", "tsoc", "old_table", "new_id");
                assertFalse(model.getResource(oldColumn).hasProperty(RDFS.domain));
                assertTrue(model.getResource(R2rmlIri.objectPropertyIri(base, "mysql81", "tsoc", "new_table", List.of("old_id")))
                        .hasProperty(RDFS.range, oldResource));
                assertTrue(model.getResource(R2rmlIri.objectPropertyIri(base, "mysql81", "tsoc", "old_table", List.of("new_id")))
                        .hasProperty(RDFS.range, model.getResource(newClass)));
            } finally {
                model.close();
            }
        }
    }

    private static ForeignKeySnapshot foreignKey(String column, String target) {
        var key = new ForeignKeySnapshot();
        key.setColumns(List.of(column));
        key.setRefTable(target);
        key.setRefColumns(List.of("id"));
        return key;
    }

    private static boolean crossJoin(TableSnapshot from, TableSnapshot to, String fromColumn, String toColumn) {
        return from.getForeignKeys().stream().anyMatch(fk ->
                fk.getColumns().stream().anyMatch(fromColumn::equalsIgnoreCase)
                        && to.getTable().equalsIgnoreCase(fk.getRefTable())
                        && fk.getRefColumns().stream().anyMatch(toColumn::equalsIgnoreCase));
    }

    private static TableSnapshot table(String name, String... columns) {
        TableSnapshot table = new TableSnapshot();
        table.setCatalog("mysql81");
        table.setSchema("tsoc");
        table.setTable(name);
        table.setColumns(java.util.Arrays.stream(columns).map(column -> new ColumnSnapshot(column, "varchar")).toList());
        table.setPrimaryKey(List.of(columns[0]));
        return table;
    }

    private static TableSnapshot copy(TableSnapshot source) {
        TableSnapshot table = table(source.getTable(), source.getColumns().stream().map(ColumnSnapshot::getName).toArray(String[]::new));
        table.setPrimaryKey(source.getPrimaryKey());
        return table;
    }
}
