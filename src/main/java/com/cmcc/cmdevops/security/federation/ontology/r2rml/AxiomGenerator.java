package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.engine.QueryExecutor;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Condition;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Axiom;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

/**
 * 从标志列和低基数取值生成公理，例如启用 / 停用。
 */
@Component
public class AxiomGenerator {

    private static final int MAX_DISTINCT = 8;
    private static final int MAX_PER_TABLE = 16;

    private final QueryExecutor queries;
    private final OntologyRepository repository;

    public AxiomGenerator(QueryExecutor queries, OntologyRepository repository) {
        this.queries = queries;
        this.repository = repository;
    }

    public List<R2rmlDiff.Item> preview(List<TableSnapshot> tables) {
        List<R2rmlDiff.Item> notes = new ArrayList<>();
        for (Axiom defined : propose(tables, repository.snapshot())) {
            notes.add(R2rmlDiff.Item.note(defined.base(), "将生成公理 " + defined.labelZh()));
        }
        return notes;
    }

    public List<R2rmlDiff.Item> write(List<TableSnapshot> tables, String onConflict) {
        List<R2rmlDiff.Item> diff = new ArrayList<>();
        Snapshot existing = repository.snapshot();
        boolean overwrite = onConflict != null && "overwrite".equalsIgnoreCase(onConflict.trim());
        Set<String> known = new LinkedHashSet<>();
        for (Axiom defined : existing.axioms()) {
            known.add(defined.name());
            if (defined.iri() != null) {
                known.add(defined.iri());
            }
        }
        for (Axiom defined : propose(tables, existing)) {
            if (!overwrite && known.contains(defined.name())) {
                diff.add(R2rmlDiff.Item.skipped(defined.base(), "公理已存在: " + defined.name()));
                continue;
            }
            try {
                repository.saveAxiomByIri(defined);
                known.add(defined.name());
                if (defined.iri() != null) {
                    known.add(defined.iri());
                }
                diff.add(R2rmlDiff.Item.added(defined.base(), defined.name()));
            } catch (RuntimeException e) {
                diff.add(R2rmlDiff.Item.skipped(defined.base(), "公理未写入: " + e.getMessage()));
            }
        }
        return diff;
    }

    private List<Axiom> propose(List<TableSnapshot> tables, Snapshot snapshot) {
        List<Axiom> defined = new ArrayList<>();
        for (TableSnapshot table : tables) {
            Concept concept = conceptOf(snapshot, table.key());
            if (concept == null || table.getColumns() == null) {
                continue;
            }
            int added = 0;
            List<ColumnSnapshot> columns = new ArrayList<>(table.getColumns());
            columns.sort((left, right) -> Boolean.compare(!flagLike(left), !flagLike(right)));
            for (ColumnSnapshot column : columns) {
                if (added >= MAX_PER_TABLE || !candidate(table, column)) {
                    continue;
                }
                Attribute attribute = attributeOf(snapshot, concept.iri(), column.getName());
                if (attribute == null) {
                    continue;
                }
                List<String> values = codeValues(snapshot, attribute);
                if (values.isEmpty()) {
                    values = joinedCodeValues(snapshot, concept, attribute);
                }
                if (values.isEmpty()) {
                    values = distinctValues(table, column.getName());
                }
                int minValues = flagLike(column) ? 1 : 2;
                if (values.size() < minValues || values.size() > MAX_DISTINCT) {
                    continue;
                }
                for (String value : values) {
                    String literal = coerce(attribute.datatype(), value);
                    if (literal == null) {
                        continue;
                    }
                    String name = safeName(table.getTable() + "_" + column.getName() + "_" + literal);
                    if (name == null) {
                        continue;
                    }
                    String label = definedLabel(concept, column.getName(), literal, snapshot, attribute);
                    defined.add(new Axiom(
                            name,
                            label,
                            null,
                            List.of(),
                            "由 " + table.key() + "." + column.getName() + " 取值生成",
                            concept.iri(),
                            List.of(new Condition(attribute.iri(), "=", literal)),
                            column.getName() + " = " + literal,
                            null,
                            false,
                            OntologyVocabulary.iri(name)));
                    added++;
                    if (added >= MAX_PER_TABLE) {
                        break;
                    }
                }
            }
        }
        return defined;
    }

    private boolean candidate(TableSnapshot table, ColumnSnapshot column) {
        if (column.getName() == null || !column.getName().matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return false;
        }
        if (table.getPrimaryKey() != null) {
            for (String pk : table.getPrimaryKey()) {
                if (column.getName().equalsIgnoreCase(pk)) {
                    return false;
                }
            }
        }
        String name = column.getName().toLowerCase(Locale.ROOT);
        String type = column.getType() == null ? "" : column.getType().toLowerCase(Locale.ROOT);
        if (CodeListGenerator.technicalColumn(column.getName())) {
            return false;
        }
        if (flagLike(column) || type.contains("bool") || type.contains("bit") || type.startsWith("tinyint")) {
            return true;
        }
        String normalized = name.replace("_", "");
        return normalized.endsWith("type") || normalized.endsWith("status") || normalized.endsWith("level")
                || normalized.endsWith("code") || normalized.endsWith("kind") || normalized.endsWith("category")
                || normalized.endsWith("state") || normalized.endsWith("flag") || normalized.endsWith("result");
    }

    private List<String> distinctValues(TableSnapshot table, String column) {
        String sql = "SELECT DISTINCT " + quoteIdent(column) + " FROM " + quoteIdent(table.getCatalog()) + "."
                + quoteIdent(table.getSchema()) + "." + quoteIdent(table.getTable()) + " WHERE " + quoteIdent(column)
                + " IS NOT NULL LIMIT " + (MAX_DISTINCT + 1);
        try {
            QueryResponse.ResultSetData data = queries.execute(sql, MAX_DISTINCT + 1);
            List<String> values = new ArrayList<>();
            for (List<Object> row : data.rows()) {
                if (row == null || row.isEmpty() || row.get(0) == null) {
                    continue;
                }
                String value = String.valueOf(row.get(0)).trim();
                if (!value.isEmpty() && value.length() <= 64) {
                    values.add(value);
                }
            }
            return values;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static Concept conceptOf(Snapshot snapshot, String table) {
        for (Concept concept : snapshot.concepts()) {
            if (concept.table() != null && concept.table().equalsIgnoreCase(table)) {
                return concept;
            }
        }
        return null;
    }

    private static Attribute attributeOf(Snapshot snapshot, String domain, String column) {
        for (Attribute attribute : snapshot.attributes()) {
            if (domain.equals(attribute.domain()) && column.equalsIgnoreCase(attribute.column())) {
                return attribute;
            }
        }
        return null;
    }

    private static List<String> codeValues(Snapshot snapshot, Attribute attribute) {
        if (attribute.codeList() == null || attribute.codeList().isBlank() || snapshot.codes() == null) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (var code : snapshot.codes()) {
            if (attribute.codeList().equals(code.codeList()) && code.value() != null && !code.value().isBlank()) {
                values.add(code.value().trim());
            }
        }
        return values;
    }

    /** 事实表编码列自己没有码值时，沿关系借用字典一端的码值。 */
    private static List<String> joinedCodeValues(Snapshot snapshot, Concept concept, Attribute attribute) {
        if (snapshot.relations() == null || attribute.column() == null) {
            return List.of();
        }
        for (var relation : snapshot.relations()) {
            Attribute other = null;
            if (concept.iri().equals(relation.domain()) && attribute.column().equalsIgnoreCase(relation.joinFrom())) {
                other = attributeOf(snapshot, relation.range(), relation.joinTo());
            } else if (concept.iri().equals(relation.range()) && attribute.column().equalsIgnoreCase(relation.joinTo())) {
                other = attributeOf(snapshot, relation.domain(), relation.joinFrom());
            }
            if (other != null) {
                List<String> values = codeValues(snapshot, other);
                if (!values.isEmpty()) {
                    return values;
                }
            }
        }
        return List.of();
    }

    private static String definedLabel(
            Concept concept, String column, String literal, Snapshot snapshot, Attribute attribute) {
        String codeLabel = null;
        if (attribute.codeList() != null && snapshot.codes() != null) {
            for (var code : snapshot.codes()) {
                if (attribute.codeList().equals(code.codeList()) && literal.equals(code.value())
                        && code.labelZh() != null && !code.labelZh().isBlank()) {
                    codeLabel = code.labelZh();
                    break;
                }
            }
        }
        String base = conceptLabel(concept);
        if (codeLabel != null) {
            return codeLabel + " · " + base;
        }
        String name = column.toLowerCase(Locale.ROOT);
        if ((name.startsWith("is") || name.equals("isuse")) && ("1".equals(literal) || "true".equals(literal))) {
            return (name.contains("use") ? "启用" : "是") + base;
        }
        if ((name.startsWith("is") || name.equals("isuse")) && ("0".equals(literal) || "false".equals(literal))) {
            return (name.contains("use") ? "停用" : "否") + base;
        }
        return base + " · " + column + "=" + literal;
    }

    private static String conceptLabel(Concept concept) {
        if (concept.labelZh() != null && !concept.labelZh().isBlank()) {
            return concept.labelZh();
        }
        if (concept.table() != null && concept.table().contains(".")) {
            return concept.table().substring(concept.table().lastIndexOf('.') + 1);
        }
        return concept.name();
    }

    private static boolean flagLike(ColumnSnapshot column) {
        if (column.getName() == null) {
            return false;
        }
        String name = column.getName().toLowerCase(Locale.ROOT);
        return name.startsWith("is") || name.endsWith("flag") || name.equals("isuse");
    }

    private static String coerce(String datatype, String value) {
        if (value == null) {
            return null;
        }
        String type = datatype == null ? "" : datatype.toLowerCase(Locale.ROOT);
        String raw = value.trim();
        if (type.contains("bool")) {
            if ("1".equals(raw) || "true".equalsIgnoreCase(raw) || "t".equalsIgnoreCase(raw)) {
                return "true";
            }
            if ("0".equals(raw) || "false".equalsIgnoreCase(raw) || "f".equalsIgnoreCase(raw)) {
                return "false";
            }
            return null;
        }
        if (type.contains("int") || type.contains("long") || type.contains("decimal")) {
            if ("true".equalsIgnoreCase(raw)) {
                return "1";
            }
            if ("false".equalsIgnoreCase(raw)) {
                return "0";
            }
        }
        return raw;
    }

    private static String safeName(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9_]+", "_");
        if (cleaned.isBlank() || !Character.isLetter(cleaned.charAt(0))) {
            cleaned = "D_" + cleaned;
        }
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }

    private static String quoteIdent(String name) {
        if (name != null && name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
