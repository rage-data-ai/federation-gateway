package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.engine.QueryExecutor;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;

/**
 * 按原先起草的码值规则，把低基数列和维表编码写成码值，并在关系两端归并到字典一侧。
 * 主键、uuid、tenant_id 这类标识列不写码值；再次生成时会去掉这些列上已有的码值。
 */
@Component
public class CodeListGenerator {

    private static final int SAMPLE_CODES = 20;
    private static final int DICTIONARY_LIMIT = 2000;
    private static final int NARROW_TABLE = 8;

    private final QueryExecutor queries;
    private final OntologyRepository repository;

    public CodeListGenerator(QueryExecutor queries, OntologyRepository repository) {
        this.queries = queries;
        this.repository = repository;
    }

    public List<R2rmlDiff.Item> write(List<TableSnapshot> tables, String onConflict) {
        List<R2rmlDiff.Item> diff = new ArrayList<>();
        boolean overwrite = onConflict != null && "overwrite".equalsIgnoreCase(onConflict.trim());
        Snapshot snapshot = repository.snapshot();
        Map<String, TableSnapshot> byKey = index(tables);
        dropIdentityCodes(snapshot, tables, diff);
        snapshot = repository.snapshot();
        for (TableSnapshot table : tables) {
            Concept concept = conceptOf(snapshot, table.key());
            if (concept == null || table.getColumns() == null) {
                continue;
            }
            for (ColumnSnapshot column : table.getColumns()) {
                if (technicalColumn(column.getName()) || identityColumn(column.getName())) {
                    continue;
                }
                Attribute attribute = attributeOf(snapshot, concept.iri(), column.getName());
                if (attribute == null || attribute.identifier()) {
                    continue;
                }
                List<String> values = topValues(table, column.getName(), SAMPLE_CODES);
                if (!codeLike(column.getName(), values)) {
                    continue;
                }
                if (!overwrite && attribute.codeList() != null && !attribute.codeList().isBlank()) {
                    continue;
                }
                String codeList = OntologyRepository.codeListName(table.key(), column.getName());
                try {
                    repository.saveAttributeByIri(withCodeList(attribute, codeList));
                    int saved = writeCodes(codeList, table, column.getName(), null, null, values);
                    diff.add(R2rmlDiff.Item.added(table.key(), codeList + " ×" + saved));
                } catch (RuntimeException e) {
                    diff.add(R2rmlDiff.Item.skipped(table.key(), "码值未写入: " + e.getMessage()));
                }
            }
            snapshot = repository.snapshot();
        }
        snapshot = repository.snapshot();
        for (Dimension dimension : findDimensions(snapshot, tables, byKey)) {
            Concept concept = conceptOf(snapshot, dimension.tableKey());
            Attribute attribute = concept == null ? null : attributeOf(snapshot, concept.iri(), dimension.codeColumn());
            if (attribute == null || attribute.identifier() || identityColumn(dimension.codeColumn())) {
                continue;
            }
            String codeList = OntologyRepository.codeListName(dimension.tableKey(), dimension.codeColumn());
            try {
                if (attribute.codeList() == null || attribute.codeList().isBlank() || overwrite) {
                    repository.saveAttributeByIri(withCodeList(attribute, codeList));
                }
                int saved = writeCodes(
                        codeList,
                        byKey.get(dimension.tableKey().toLowerCase(Locale.ROOT)),
                        dimension.codeColumn(),
                        dimension.labelColumn(),
                        dimension.commentColumn(),
                        List.of());
                diff.add(R2rmlDiff.Item.note(dimension.tableKey(), "维表码值 " + codeList + " ×" + saved));
            } catch (RuntimeException e) {
                diff.add(R2rmlDiff.Item.skipped(dimension.tableKey(), "维表码值未写入: " + e.getMessage()));
            }
            snapshot = repository.snapshot();
        }
        mergeByRelation(byKey, tables, diff);
        return diff;
    }

    private void mergeByRelation(Map<String, TableSnapshot> byKey, List<TableSnapshot> tables, List<R2rmlDiff.Item> diff) {
        Snapshot snapshot = repository.snapshot();
        Set<String> drafted = new LinkedHashSet<>();
        tables.forEach(table -> drafted.add(table.key().toLowerCase(Locale.ROOT)));
        for (Relation relation : snapshot.relations()) {
            Attribute from = attributeOf(snapshot, relation.domain(), relation.joinFrom());
            Attribute to = attributeOf(snapshot, relation.range(), relation.joinTo());
            if (from == null || to == null) {
                continue;
            }
            boolean fromDim = dimensionAttribute(snapshot, byKey, drafted, from);
            boolean toDim = dimensionAttribute(snapshot, byKey, drafted, to);
            if (fromDim == toDim) {
                continue;
            }
            Attribute owner = toDim ? to : from;
            Attribute fact = toDim ? from : to;
            if (owner.codeList() == null || owner.codeList().isBlank()
                    || fact.codeList() == null || fact.codeList().isBlank()
                    || fact.codeList().equals(owner.codeList())) {
                continue;
            }
            try {
                repository.saveAttributeByIri(withCodeList(fact, null));
                diff.add(R2rmlDiff.Item.note(fact.domain(), fact.column() + " 的码值归到 " + owner.column()));
            } catch (RuntimeException e) {
                diff.add(R2rmlDiff.Item.skipped(fact.domain(), "码值归并失败: " + e.getMessage()));
            }
            snapshot = repository.snapshot();
        }
    }

    private boolean dimensionAttribute(
            Snapshot snapshot, Map<String, TableSnapshot> byKey, Set<String> drafted, Attribute attribute) {
        Concept concept = snapshot.concepts().stream()
                .filter(item -> attribute.domain() != null && attribute.domain().equals(item.iri()))
                .findFirst()
                .orElse(null);
        if (concept == null || concept.table() == null || !drafted.contains(concept.table().toLowerCase(Locale.ROOT))) {
            return false;
        }
        TableSnapshot table = byKey.get(concept.table().toLowerCase(Locale.ROOT));
        if (table == null || attribute.column() == null) {
            return false;
        }
        for (Dimension dimension : findDimensions(snapshot, List.of(table), byKey)) {
            if (attribute.column().equalsIgnoreCase(dimension.codeColumn())) {
                return true;
            }
        }
        return businessCount(table) <= NARROW_TABLE && attribute.column().equalsIgnoreCase(dimensionCodeColumn(table, snapshot));
    }

    private List<Dimension> findDimensions(Snapshot snapshot, List<TableSnapshot> tables, Map<String, TableSnapshot> byKey) {
        Map<String, Dimension> found = new LinkedHashMap<>();
        for (Relation relation : snapshot.relations()) {
            addDimensionSide(snapshot, byKey, relation.range(), relation.joinTo(), found);
            addDimensionSide(snapshot, byKey, relation.domain(), relation.joinFrom(), found);
        }
        for (TableSnapshot table : tables) {
            if (businessCount(table) > NARROW_TABLE) {
                continue;
            }
            String code = dimensionCodeColumn(table, snapshot);
            TextPair text = textColumns(table, code);
            if (code == null || text.label() == null) {
                continue;
            }
            found.putIfAbsent(dimensionKey(table.key(), code),
                    new Dimension(table.key(), code, text.label(), text.comment()));
        }
        return List.copyOf(found.values());
    }

    private void addDimensionSide(
            Snapshot snapshot,
            Map<String, TableSnapshot> byKey,
            String conceptKey,
            String joinColumn,
            Map<String, Dimension> found) {
        Concept concept = snapshot.concepts().stream()
                .filter(item -> conceptKey != null && (conceptKey.equals(item.iri()) || conceptKey.equals(item.name())))
                .findFirst()
                .orElse(null);
        if (concept == null || concept.table() == null || joinColumn == null) {
            return;
        }
        TableSnapshot table = byKey.get(concept.table().toLowerCase(Locale.ROOT));
        if (table == null || table.getColumns() == null || table.getColumns().size() > NARROW_TABLE) {
            return;
        }
        TextPair text = textColumns(table, joinColumn);
        if (text.label() == null) {
            return;
        }
        found.putIfAbsent(dimensionKey(table.key(), joinColumn),
                new Dimension(table.key(), joinColumn, text.label(), text.comment()));
    }

    private int writeCodes(
            String codeList,
            TableSnapshot table,
            String codeColumn,
            String labelColumn,
            String commentColumn,
            List<String> sampled) {
        if (table == null) {
            return 0;
        }
        Map<String, String[]> dictionary = labelColumn == null
                ? Map.of()
                : dictionaryRows(table, codeColumn, labelColumn, commentColumn);
        List<String> values = sampled == null || sampled.isEmpty()
                ? new ArrayList<>(dictionary.keySet())
                : sampled;
        if (values.isEmpty()) {
            values = topValues(table, codeColumn, labelColumn == null ? SAMPLE_CODES : DICTIONARY_LIMIT);
        }
        int saved = 0;
        int limit = labelColumn == null ? SAMPLE_CODES : DICTIONARY_LIMIT;
        Set<String> seen = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank() || value.length() > 64 || !seen.add(value) || saved >= limit) {
                continue;
            }
            String name = safeName(codeList + "_" + value);
            String[] labels = dictionary.get(value);
            String label = labels != null && labels[0] != null && !labels[0].isBlank()
                    ? labels[0]
                    : flagLabel(codeColumn, value);
            String comment = labels != null && labels.length > 1 ? labels[1] : null;
            List<String> aliases = comment != null && !comment.isBlank() && !comment.equals(label) && comment.length() <= 80
                    ? List.of(comment)
                    : List.of();
            try {
                repository.saveCode(new Code(name, codeList, value, clip(label, 200), null, aliases, clip(comment, 200)));
                saved++;
            } catch (RuntimeException ignored) {
                // 同名码值已存在时跳过
            }
        }
        return saved;
    }

    private Map<String, String[]> dictionaryRows(
            TableSnapshot table, String codeColumn, String labelColumn, String commentColumn) {
        String select = quoteIdent(codeColumn) + ", max(" + quoteIdent(labelColumn) + ")";
        if (commentColumn != null && !commentColumn.isBlank()) {
            select += ", max(" + quoteIdent(commentColumn) + ")";
        }
        String sql = "SELECT " + select + " FROM " + quoteIdent(table.getCatalog()) + "." + quoteIdent(table.getSchema())
                + "." + quoteIdent(table.getTable()) + " WHERE " + quoteIdent(codeColumn) + " IS NOT NULL GROUP BY "
                + quoteIdent(codeColumn) + " LIMIT " + DICTIONARY_LIMIT;
        Map<String, String[]> labels = new LinkedHashMap<>();
        try {
            QueryResponse.ResultSetData data = queries.execute(sql, DICTIONARY_LIMIT);
            for (List<Object> row : data.rows()) {
                if (row == null || row.isEmpty() || row.get(0) == null) {
                    continue;
                }
                String code = String.valueOf(row.get(0)).trim();
                String label = row.size() > 1 && row.get(1) != null ? String.valueOf(row.get(1)).trim() : code;
                String comment = row.size() > 2 && row.get(2) != null ? String.valueOf(row.get(2)).trim() : null;
                if (!code.isEmpty()) {
                    labels.put(code, new String[] {label.isBlank() ? code : label, comment});
                }
            }
        } catch (RuntimeException ignored) {
            return Map.of();
        }
        return labels;
    }

    /** 去掉本次选中表里标识列上的码值集合，集合没有别的属性使用时连同码值一起删除。 */
    private void dropIdentityCodes(Snapshot snapshot, List<TableSnapshot> tables, List<R2rmlDiff.Item> diff) {
        Set<String> drafted = new LinkedHashSet<>();
        tables.forEach(table -> drafted.add(table.key().toLowerCase(Locale.ROOT)));
        for (Attribute attribute : snapshot.attributes()) {
            if (attribute.codeList() == null || attribute.codeList().isBlank()) {
                continue;
            }
            if (!attribute.identifier() && !identityColumn(attribute.column())) {
                continue;
            }
            Concept concept = snapshot.concepts().stream()
                    .filter(item -> attribute.domain() != null
                            && (attribute.domain().equals(item.iri()) || attribute.domain().equals(item.name())))
                    .findFirst()
                    .orElse(null);
            if (concept == null || concept.table() == null || !drafted.contains(concept.table().toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                repository.saveAttributeByIri(withCodeList(attribute, null));
                diff.add(R2rmlDiff.Item.note(concept.table(), "标识列 " + attribute.column() + " 不保留码值"));
            } catch (RuntimeException e) {
                diff.add(R2rmlDiff.Item.skipped(concept.table(), "标识列码值未去掉: " + e.getMessage()));
            }
        }
    }

    static boolean identityColumn(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String normalized = name.toLowerCase(Locale.ROOT);
        return normalized.equals("id")
                || normalized.equals("tenant_id")
                || normalized.endsWith("_id")
                || normalized.endsWith("uuid");
    }

    static boolean codeLike(String name, List<String> samples) {
        if (identityColumn(name)) {
            return false;
        }
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT).replace("_", "");
        List<String> values = samples == null ? List.of() : samples.stream().filter(value -> value != null && !value.isBlank()).toList();
        if (normalized.endsWith("name") || normalized.endsWith("host") || normalized.endsWith("path")
                || normalized.endsWith("description") || normalized.endsWith("reason") || normalized.endsWith("message")
                || normalized.endsWith("user") || normalized.endsWith("comment")) {
            return false;
        }
        if (values.stream().anyMatch(value -> value.length() > 24)) {
            return false;
        }
        if (normalized.endsWith("type") || normalized.endsWith("status") || normalized.endsWith("level")
                || normalized.endsWith("code") || normalized.endsWith("kind") || normalized.endsWith("category")
                || normalized.endsWith("state") || normalized.endsWith("flag") || normalized.endsWith("result")
                || normalized.startsWith("is") || normalized.equals("isuse")) {
            return !values.isEmpty();
        }
        return enumerated(values);
    }

    private static boolean enumerated(List<String> values) {
        if (values.isEmpty() || values.stream().anyMatch(value -> value.length() > 6)) {
            return false;
        }
        long distinct = values.stream().distinct().count();
        if (distinct < values.size()) {
            return true;
        }
        return values.stream().allMatch(value -> value.matches("\\d{1,4}"));
    }

    private String dimensionCodeColumn(TableSnapshot table, Snapshot snapshot) {
        String shared = null;
        String fallback = null;
        if (table.getColumns() == null) {
            return table.getPrimaryKey() != null && table.getPrimaryKey().size() == 1 ? table.getPrimaryKey().get(0) : null;
        }
        for (ColumnSnapshot column : table.getColumns()) {
            if (column.getName() == null || technicalColumn(column.getName()) || textType(column)) {
                continue;
            }
            if (sharedWithOther(column.getName(), table.key(), snapshot)) {
                shared = column.getName();
            } else if (fallback == null && (numericType(column) || codeLike(column.getName(), List.of("1")))) {
                fallback = column.getName();
            }
        }
        if (shared != null) {
            return shared;
        }
        if (fallback != null) {
            return fallback;
        }
        return table.getPrimaryKey() != null && table.getPrimaryKey().size() == 1 ? table.getPrimaryKey().get(0) : null;
    }

    private static boolean sharedWithOther(String column, String tableKey, Snapshot snapshot) {
        if (snapshot == null || snapshot.attributes() == null) {
            return false;
        }
        for (Attribute attribute : snapshot.attributes()) {
            if (attribute.column() != null && attribute.column().equalsIgnoreCase(column)
                    && attribute.domain() != null) {
                Concept owner = snapshot.concepts().stream()
                        .filter(concept -> attribute.domain().equals(concept.iri()) || attribute.domain().equals(concept.name()))
                        .findFirst()
                        .orElse(null);
                if (owner != null && owner.table() != null && !owner.table().equalsIgnoreCase(tableKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static TextPair textColumns(TableSnapshot table, String code) {
        if (table.getColumns() == null || code == null) {
            return new TextPair(null, null);
        }
        List<ColumnSnapshot> texts = new ArrayList<>();
        for (ColumnSnapshot column : table.getColumns()) {
            if (column.getName() == null || column.getName().equalsIgnoreCase(code) || technicalColumn(column.getName())) {
                continue;
            }
            if (textType(column)) {
                texts.add(column);
            }
        }
        if (texts.isEmpty()) {
            return new TextPair(null, null);
        }
        texts.sort((left, right) -> Integer.compare(nameScore(left.getName()), nameScore(right.getName())));
        String label = texts.get(0).getName();
        String comment = texts.size() > 1 ? texts.get(texts.size() - 1).getName() : null;
        if (comment != null && comment.equalsIgnoreCase(label)) {
            comment = null;
        }
        return new TextPair(label, comment);
    }

    private static int nameScore(String name) {
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (normalized.contains("name") || normalized.equals("label") || normalized.equals("title")) {
            return 0;
        }
        if (normalized.contains("desc") || normalized.contains("comment") || normalized.contains("remark")) {
            return 2;
        }
        return 1;
    }

    List<String> topValues(TableSnapshot table, String column, int limit) {
        String sql = "SELECT " + quoteIdent(column) + " FROM " + quoteIdent(table.getCatalog()) + "."
                + quoteIdent(table.getSchema()) + "." + quoteIdent(table.getTable()) + " WHERE " + quoteIdent(column)
                + " IS NOT NULL GROUP BY " + quoteIdent(column) + " ORDER BY count(*) DESC LIMIT " + limit;
        try {
            QueryResponse.ResultSetData data = queries.execute(sql, limit);
            List<String> values = new ArrayList<>();
            for (List<Object> row : data.rows()) {
                if (row == null || row.isEmpty() || row.get(0) == null) {
                    continue;
                }
                String value = String.valueOf(row.get(0)).trim();
                if (!value.isEmpty()) {
                    values.add(value);
                }
            }
            return values;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    static boolean technicalColumn(String name) {
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return normalized.startsWith("standby") || normalized.startsWith("ext") || normalized.startsWith("_partition")
                || normalized.equals("version") || normalized.equals("sign");
    }

    static int businessCount(TableSnapshot table) {
        if (table.getColumns() == null) {
            return 0;
        }
        int count = 0;
        for (ColumnSnapshot column : table.getColumns()) {
            if (!technicalColumn(column.getName())) {
                count++;
            }
        }
        return count;
    }

    private static boolean textType(ColumnSnapshot column) {
        String type = column.getType() == null ? "" : column.getType().toLowerCase(Locale.ROOT);
        return type.contains("char") || type.contains("string") || type.contains("text");
    }

    private static boolean numericType(ColumnSnapshot column) {
        String type = column.getType() == null ? "" : column.getType().toLowerCase(Locale.ROOT);
        return type.contains("int") || type.contains("number") || type.contains("decimal")
                || type.contains("numeric") || type.contains("double") || type.contains("float");
    }

    private static Attribute withCodeList(Attribute attribute, String codeList) {
        return new Attribute(
                attribute.name(),
                attribute.labelZh(),
                attribute.labelEn(),
                attribute.aliases(),
                attribute.comment(),
                attribute.domain(),
                attribute.datatype() == null || attribute.datatype().isBlank() ? "string" : attribute.datatype(),
                attribute.column(),
                attribute.unit(),
                attribute.identifier(),
                codeList,
                attribute.iri());
    }

    static Concept conceptOf(Snapshot snapshot, String table) {
        for (Concept concept : snapshot.concepts()) {
            if (concept.table() != null && concept.table().equalsIgnoreCase(table)) {
                return concept;
            }
        }
        return null;
    }

    static Attribute attributeOf(Snapshot snapshot, String domain, String column) {
        if (domain == null || column == null) {
            return null;
        }
        for (Attribute attribute : snapshot.attributes()) {
            if (domain.equals(attribute.domain()) && column.equalsIgnoreCase(attribute.column())) {
                return attribute;
            }
        }
        return null;
    }

    private static String flagLabel(String column, String value) {
        String name = column == null ? "" : column.toLowerCase(Locale.ROOT);
        if (!(name.startsWith("is") || name.equals("isuse") || name.endsWith("flag"))) {
            return value;
        }
        if ("1".equals(value) || "true".equalsIgnoreCase(value)) {
            return name.contains("use") ? "启用" : "是";
        }
        if ("0".equals(value) || "false".equalsIgnoreCase(value)) {
            return name.contains("use") ? "停用" : "否";
        }
        return value;
    }

    private static String safeName(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9_]+", "_");
        if (cleaned.isBlank() || !Character.isLetter(cleaned.charAt(0))) {
            cleaned = "C_" + cleaned;
        }
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }

    private static String quoteIdent(String name) {
        if (name != null && name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static String clip(String text, int max) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static Map<String, TableSnapshot> index(List<TableSnapshot> tables) {
        Map<String, TableSnapshot> byKey = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            byKey.put(table.key().toLowerCase(Locale.ROOT), table);
        }
        return byKey;
    }

    private static String dimensionKey(String tableKey, String column) {
        return tableKey.toLowerCase(Locale.ROOT) + "|" + column.toLowerCase(Locale.ROOT);
    }

    record Dimension(String tableKey, String codeColumn, String labelColumn, String commentColumn) {
    }

    private record TextPair(String label, String comment) {
    }
}
