package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;

import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.ForeignKeySnapshot;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

/**
 * 从已采集元数据生成直接映射，对应 Stardog {@code MappingGenerator}。
 * 不写 ABox，不物化业务数据。
 */
public final class DirectMappingGenerator {

    private DirectMappingGenerator() {
    }

    public record Generated(String r2rml, List<R2rmlDiff.Item> notes) {
    }

    public static Generated generate(String baseIri, List<TableSnapshot> tables) {
        Model model = ModelFactory.createDefaultModel();
        model.setNsPrefix("rr", R2rmlVocabulary.NS);
        model.setNsPrefix("xsd", "http://www.w3.org/2001/XMLSchema#");
        List<R2rmlDiff.Item> notes = new ArrayList<>();
        Map<String, TableSnapshot> byKey = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            byKey.put(table.key().toLowerCase(Locale.ROOT), table);
        }
        Map<String, Resource> maps = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            Resource triplesMap = model.createResource(mapIri(baseIri, table));
            triplesMap.addProperty(RDF.type, R2rmlVocabulary.TRIPLES_MAP);
            Resource logical = model.createResource();
            logical.addProperty(R2rmlVocabulary.TABLE_NAME, R2rmlIri.qualifiedTable(
                    table.getCatalog(), table.getSchema(), table.getTable()));
            triplesMap.addProperty(R2rmlVocabulary.LOGICAL_TABLE, logical);
            Resource subject = model.createResource();
            List<String> pk = table.getPrimaryKey() == null ? List.of() : table.getPrimaryKey();
            if (pk.isEmpty()) {
                subject.addProperty(R2rmlVocabulary.TERM_TYPE, R2rmlVocabulary.BLANK_NODE);
            } else {
                subject.addProperty(
                        R2rmlVocabulary.TEMPLATE,
                        R2rmlIri.subjectTemplate(baseIri, table.getCatalog(), table.getSchema(), table.getTable(), pk));
            }
            subject.addProperty(
                    R2rmlVocabulary.CLASS,
                    model.createResource(R2rmlIri.classIri(
                            baseIri, table.getCatalog(), table.getSchema(), table.getTable())));
            triplesMap.addProperty(R2rmlVocabulary.SUBJECT_MAP, subject);
            maps.put(table.key().toLowerCase(Locale.ROOT), triplesMap);
        }
        for (TableSnapshot table : tables) {
            Resource triplesMap = maps.get(table.key().toLowerCase(Locale.ROOT));
            Set<String> fkColumns = fkColumns(table);
            for (ColumnSnapshot column : table.getColumns()) {
                if (column.getName() == null || fkColumns.contains(column.getName().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                Resource pom = model.createResource();
                pom.addProperty(
                        R2rmlVocabulary.PREDICATE,
                        model.createResource(R2rmlIri.datatypePropertyIri(
                                baseIri, table.getCatalog(), table.getSchema(), table.getTable(), column.getName())));
                Resource object = model.createResource();
                object.addProperty(R2rmlVocabulary.COLUMN, column.getName());
                object.addProperty(R2rmlVocabulary.DATATYPE, model.createResource(xsdOf(column.getType())));
                pom.addProperty(R2rmlVocabulary.OBJECT_MAP, object);
                triplesMap.addProperty(R2rmlVocabulary.PREDICATE_OBJECT_MAP, pom);
            }
            if (table.getForeignKeys() == null) {
                continue;
            }
            for (ForeignKeySnapshot fk : table.getForeignKeys()) {
                String parentKey = parentKey(table, fk);
                TableSnapshot parent = byKey.get(parentKey);
                if (parent == null) {
                    notes.add(R2rmlDiff.Item.skipped(
                            table.key(),
                            "外键父表不在本次映射范围内: " + parentKey + "，未生成对象属性"));
                    continue;
                }
                Resource pom = model.createResource();
                pom.addProperty(
                        R2rmlVocabulary.PREDICATE,
                        model.createResource(R2rmlIri.objectPropertyIri(
                                baseIri, table.getCatalog(), table.getSchema(), table.getTable(), fk.getColumns())));
                Resource object = model.createResource();
                object.addProperty(R2rmlVocabulary.PARENT_TRIPLES_MAP, maps.get(parentKey));
                object.addProperty(R2rmlVocabulary.TERM_TYPE, R2rmlVocabulary.IRI);
                List<String> parents = fk.getRefColumns() == null || fk.getRefColumns().isEmpty()
                        ? parent.getPrimaryKey()
                        : fk.getRefColumns();
                int n = Math.min(fk.getColumns().size(), parents.size());
                for (int i = 0; i < n; i++) {
                    Resource join = model.createResource();
                    join.addProperty(R2rmlVocabulary.CHILD, fk.getColumns().get(i));
                    join.addProperty(R2rmlVocabulary.PARENT, parents.get(i));
                    object.addProperty(R2rmlVocabulary.JOIN_CONDITION, join);
                }
                pom.addProperty(R2rmlVocabulary.OBJECT_MAP, object);
                triplesMap.addProperty(R2rmlVocabulary.PREDICATE_OBJECT_MAP, pom);
            }
        }
        StringWriter out = new StringWriter();
        model.write(out, "TTL");
        return new Generated(forceFullIris(out.toString()), notes);
    }

    static String forceFullIris(String turtle) {
        // Jena 对含 / 的片段可能写出非法前缀名；统一保证业务 IRI 以完整 <...> 出现。
        return turtle.replaceAll("(?m)^@prefix soc:.*\\R?", "");
    }

    private static String mapIri(String base, TableSnapshot table) {
        return OntologyVocabulary.FED + "mapping/" + R2rmlIri.encode(table.getCatalog()) + "/"
                + R2rmlIri.encode(table.getSchema()) + "/" + R2rmlIri.encode(table.getTable());
    }

    private static Set<String> fkColumns(TableSnapshot table) {
        Set<String> columns = new LinkedHashSet<>();
        if (table.getForeignKeys() == null) {
            return columns;
        }
        for (ForeignKeySnapshot fk : table.getForeignKeys()) {
            if (fk.getColumns() != null) {
                fk.getColumns().forEach(column -> columns.add(column.toLowerCase(Locale.ROOT)));
            }
        }
        return columns;
    }

    private static String parentKey(TableSnapshot child, ForeignKeySnapshot fk) {
        String catalog = blank(fk.getRefCatalog()) ? child.getCatalog() : fk.getRefCatalog();
        String schema = blank(fk.getRefSchema()) ? child.getSchema() : fk.getRefSchema();
        return (catalog + "." + schema + "." + fk.getRefTable()).toLowerCase(Locale.ROOT);
    }

    static String xsdOf(String sqlType) {
        String type = sqlType == null ? "" : sqlType.toLowerCase(Locale.ROOT);
        String xsd = "http://www.w3.org/2001/XMLSchema#";
        if (type.contains("bigint") || type.contains("long")) {
            return xsd + "long";
        }
        if (type.contains("int")) {
            return xsd + "integer";
        }
        if (type.contains("decimal") || type.contains("numeric") || type.contains("number")) {
            return xsd + "decimal";
        }
        if (type.contains("double") || type.contains("float") || type.contains("real")) {
            return xsd + "double";
        }
        if (type.contains("timestamp") || type.contains("datetime")) {
            return xsd + "dateTime";
        }
        if (type.equals("date") || type.startsWith("date")) {
            return xsd + "date";
        }
        if (type.contains("bool")) {
            return xsd + "boolean";
        }
        return xsd + "string";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
