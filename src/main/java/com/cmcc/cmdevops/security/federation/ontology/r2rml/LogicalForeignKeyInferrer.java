package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.ForeignKeySnapshot;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;

/**
 * 业务库常常不声明外键。按主键名、父引用列和 {@code 表名_id} 在本次映射涉及的表之间推断 Join。
 * 增量导入时，调用方应把同主题域里已经映射过的表一并传入。
 */
public final class LogicalForeignKeyInferrer {

    private static final Set<String> GENERIC_KEYS = Set.of("id", "uuid", "pk", "key");
    private static final Set<String> PARENT_COLUMNS = Set.of(
            "parentid", "parent_id", "pid", "preid", "pre_id", "superiorid", "superior_id");

    private LogicalForeignKeyInferrer() {
    }

    public static List<R2rmlDiff.Item> infer(List<TableSnapshot> tables) {
        List<R2rmlDiff.Item> notes = new ArrayList<>();
        Map<String, TableSnapshot> byName = new LinkedHashMap<>();
        Map<String, List<TableSnapshot>> byPk = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            byName.put(table.getTable().toLowerCase(Locale.ROOT), table);
            if (table.getPrimaryKey() != null) {
                for (String pk : table.getPrimaryKey()) {
                    if (pk != null && !pk.isBlank()) {
                        byPk.computeIfAbsent(pk.toLowerCase(Locale.ROOT), ignored -> new ArrayList<>()).add(table);
                    }
                }
            }
        }
        for (TableSnapshot table : tables) {
            Set<String> claimed = claimedColumns(table);
            if (table.getColumns() == null) {
                continue;
            }
            for (ColumnSnapshot column : table.getColumns()) {
                if (column.getName() == null || claimed.contains(column.getName().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                ForeignKeySnapshot inferred = inferOne(table, column.getName(), byName, byPk);
                if (inferred == null) {
                    continue;
                }
                table.getForeignKeys().add(inferred);
                claimed.add(column.getName().toLowerCase(Locale.ROOT));
                notes.add(R2rmlDiff.Item.note(
                        table.key(),
                        "推断关系 " + column.getName() + " → " + inferred.getRefTable() + "."
                                + String.join(",", inferred.getRefColumns())));
            }
        }
        notes.addAll(inferSharedColumns(tables));
        return notes;
    }

    /** 原先起草会把同名或同义的 id/code/uuid/字段名列连起来，例如 enname = field_en_name。 */
    private static List<R2rmlDiff.Item> inferSharedColumns(List<TableSnapshot> tables) {
        List<R2rmlDiff.Item> notes = new ArrayList<>();
        Map<String, List<JoinEnd>> groups = new LinkedHashMap<>();
        for (int i = 0; i < tables.size(); i++) {
            TableSnapshot table = tables.get(i);
            if (table.getColumns() == null) {
                continue;
            }
            for (ColumnSnapshot column : table.getColumns()) {
                if (column.getName() == null || timeLike(column.getName())) {
                    continue;
                }
                for (String key : joinGroupKeys(column.getName())) {
                    groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new JoinEnd(table, column.getName()));
                }
            }
        }
        for (List<JoinEnd> ends : groups.values()) {
            if (ends.size() < 2) {
                continue;
            }
            JoinEnd hub = ends.get(0);
            for (int i = 1; i < ends.size(); i++) {
                if (preferRange(ends.get(i).table, ends.get(i).column, hub.table, hub.column)) {
                    hub = ends.get(i);
                }
            }
            for (JoinEnd end : ends) {
                if (end.table == hub.table) {
                    continue;
                }
                if (alreadyJoined(end.table, end.column) || hasJoin(end.table, end.column, hub.table.getTable(), hub.column)) {
                    continue;
                }
                end.table.getForeignKeys().add(fk(end.table, end.column, hub.table, hub.column));
                notes.add(R2rmlDiff.Item.note(
                        end.table.key(),
                        "推断关系 " + end.column + " → " + hub.table.getTable() + "." + hub.column));
            }
        }
        return notes;
    }

    private static List<String> joinGroupKeys(String column) {
        List<String> keys = new ArrayList<>();
        String normalized = compact(column);
        if (sameJoinName(normalized)) {
            keys.add("same:" + normalized);
        }
        if ((normalized.endsWith("type") || normalized.endsWith("code")) && normalized.length() >= 7) {
            keys.add("pair:" + normalized.substring(0, normalized.length() - 4));
        }
        String synonym = synonymKey(column);
        if (synonym.length() >= 4 && !synonym.equals("name") && synonym.endsWith("name")) {
            keys.add("syn:" + synonym);
        }
        return keys;
    }

    static boolean sameJoinName(String normalized) {
        if (normalized.equals("id") || normalized.equals("time") || normalized.equals("name")
                || normalized.equals("status") || normalized.equals("type") || normalized.equals("code")) {
            return false;
        }
        return normalized.contains("id") || normalized.endsWith("code") || normalized.endsWith("key")
                || normalized.endsWith("uuid");
    }

    static boolean sameJoinColumn(String left, String right) {
        if (left == null || right == null || !left.equalsIgnoreCase(right) || timeLike(left)) {
            return false;
        }
        return sameJoinName(compact(left));
    }

    static boolean synonymJoinColumn(String left, String right) {
        if (left == null || right == null || left.equalsIgnoreCase(right) || timeLike(left) || timeLike(right)) {
            return false;
        }
        List<String> leftKeys = joinGroupKeys(left);
        List<String> rightKeys = joinGroupKeys(right);
        for (String key : leftKeys) {
            if (!key.startsWith("same:") && rightKeys.contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean timeLike(String column) {
        String normalized = compact(column);
        return normalized.endsWith("time") || normalized.endsWith("date") || normalized.equals("createtime")
                || normalized.equals("updatetime");
    }

    private static String synonymKey(String column) {
        String compact = compact(column);
        if (compact.startsWith("field") && compact.length() > 5) {
            compact = compact.substring(5);
        }
        return compact;
    }

    private static boolean alreadyJoined(TableSnapshot table, String column) {
        if (table.getForeignKeys() == null) {
            return false;
        }
        for (ForeignKeySnapshot fk : table.getForeignKeys()) {
            if (fk.getColumns() != null && fk.getColumns().stream().anyMatch(column::equalsIgnoreCase)) {
                return true;
            }
        }
        return false;
    }

    private record JoinEnd(TableSnapshot table, String column) {
    }

    private static boolean preferRange(TableSnapshot candidate, String candidateColumn, TableSnapshot other, String otherColumn) {
        boolean candidatePk = singlePrimaryKey(candidate, candidateColumn);
        boolean otherPk = singlePrimaryKey(other, otherColumn);
        if (candidatePk != otherPk) {
            return candidatePk;
        }
        int candidateCols = candidate.getColumns() == null ? 0 : candidate.getColumns().size();
        int otherCols = other.getColumns() == null ? 0 : other.getColumns().size();
        if (candidateCols != otherCols) {
            return candidateCols < otherCols;
        }
        return candidate.getTable().compareToIgnoreCase(other.getTable()) < 0;
    }

    private static boolean hasJoin(TableSnapshot table, String column, String refTable, String refColumn) {
        if (table.getForeignKeys() == null) {
            table.setForeignKeys(new ArrayList<>());
        }
        for (ForeignKeySnapshot fk : table.getForeignKeys()) {
            if (fk.getColumns() != null && fk.getColumns().stream().anyMatch(column::equalsIgnoreCase)
                    && refTable.equalsIgnoreCase(fk.getRefTable())
                    && fk.getRefColumns() != null
                    && fk.getRefColumns().stream().anyMatch(refColumn::equalsIgnoreCase)) {
                return true;
            }
        }
        return false;
    }

    private static String compact(String value) {
        return value.toLowerCase(Locale.ROOT).replace("_", "");
    }

    private static ForeignKeySnapshot inferOne(
            TableSnapshot table,
            String column,
            Map<String, TableSnapshot> byName,
            Map<String, List<TableSnapshot>> byPk) {
        String lower = column.toLowerCase(Locale.ROOT);
        if (isOwnPrimaryKey(table, column)
                && !(PARENT_COLUMNS.contains(lower) || lower.startsWith("parent_"))) {
            return null;
        }
        if ((PARENT_COLUMNS.contains(lower) || lower.startsWith("parent_"))
                && table.getPrimaryKey() != null && !table.getPrimaryKey().isEmpty()) {
            String selfKey = selfParentKey(table, lower);
            if (selfKey != null) {
                return fk(table, column, table, selfKey);
            }
        }
        TableSnapshot named = matchTableId(column, byName);
        if (named != null && named.getPrimaryKey() != null && named.getPrimaryKey().size() == 1) {
            return fk(table, column, named, named.getPrimaryKey().get(0));
        }
        List<TableSnapshot> parents = byPk.getOrDefault(lower, List.of());
        List<TableSnapshot> candidates = new ArrayList<>();
        for (TableSnapshot parent : parents) {
            if (parent == table || GENERIC_KEYS.contains(lower)) {
                continue;
            }
            if (parent.getPrimaryKey() != null && parent.getPrimaryKey().size() == 1) {
                candidates.add(parent);
            }
        }
        if (candidates.size() == 1) {
            TableSnapshot parent = candidates.get(0);
            return fk(table, column, parent, parent.getPrimaryKey().get(0));
        }
        if (candidates.size() > 1) {
            TableSnapshot namedParent = uniqueNameMatch(column, candidates);
            if (namedParent != null) {
                return fk(table, column, namedParent, namedParent.getPrimaryKey().get(0));
            }
        }
        return suffixPkMatch(table, column, byPk);
    }

    private static ForeignKeySnapshot suffixPkMatch(
            TableSnapshot table, String column, Map<String, List<TableSnapshot>> byPk) {
        String lower = column.toLowerCase(Locale.ROOT);
        TableSnapshot matched = null;
        String matchedPk = null;
        for (Map.Entry<String, List<TableSnapshot>> entry : byPk.entrySet()) {
            String pk = entry.getKey();
            if (GENERIC_KEYS.contains(pk) || pk.length() < 3) {
                continue;
            }
            if (!lower.equals(pk) && (lower.endsWith("_" + pk) || lower.endsWith(pk))) {
                if (entry.getValue().size() != 1) {
                    continue;
                }
                if (matched != null) {
                    return null;
                }
                matched = entry.getValue().get(0);
                matchedPk = pkColumn(matched, pk);
            }
        }
        return matched == null ? null : fk(table, column, matched, matchedPk);
    }

    private static TableSnapshot matchTableId(String column, Map<String, TableSnapshot> byName) {
        String lower = column.toLowerCase(Locale.ROOT);
        if (lower.endsWith("_id") && lower.length() > 3) {
            TableSnapshot table = byName.get(lower.substring(0, lower.length() - 3));
            if (table != null) {
                return table;
            }
        }
        if (lower.endsWith("id") && lower.length() > 2) {
            return byName.get(lower.substring(0, lower.length() - 2));
        }
        return null;
    }

    private static TableSnapshot uniqueNameMatch(String column, List<TableSnapshot> candidates) {
        String lower = column.toLowerCase(Locale.ROOT);
        TableSnapshot matched = null;
        for (TableSnapshot candidate : candidates) {
            String table = candidate.getTable().toLowerCase(Locale.ROOT);
            if (lower.contains(table) || table.contains(lower.replace("_id", "").replace("id", ""))) {
                if (matched != null) {
                    return null;
                }
                matched = candidate;
            }
        }
        return matched;
    }

    private static String selfParentKey(TableSnapshot table, String column) {
        if (table.getPrimaryKey() == null || table.getPrimaryKey().isEmpty()) {
            return null;
        }
        if (PARENT_COLUMNS.contains(column)) {
            return table.getPrimaryKey().get(0);
        }
        String rest = column.startsWith("parent_") ? column.substring("parent_".length()) : column;
        for (String pk : table.getPrimaryKey()) {
            if (pk != null && rest.equalsIgnoreCase(pk)) {
                return pk;
            }
        }
        return table.getPrimaryKey().size() == 1 ? table.getPrimaryKey().get(0) : null;
    }

    private static String pkColumn(TableSnapshot table, String pk) {
        if (table.getPrimaryKey() != null) {
            for (String column : table.getPrimaryKey()) {
                if (column != null && column.equalsIgnoreCase(pk)) {
                    return column;
                }
            }
        }
        return pk;
    }

    private static boolean singlePrimaryKey(TableSnapshot table, String column) {
        return table.getPrimaryKey() != null && table.getPrimaryKey().size() == 1 && isOwnPrimaryKey(table, column);
    }

    private static boolean isOwnPrimaryKey(TableSnapshot table, String column) {
        if (table.getPrimaryKey() == null) {
            return false;
        }
        for (String pk : table.getPrimaryKey()) {
            if (column.equalsIgnoreCase(pk)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> claimedColumns(TableSnapshot table) {
        Set<String> claimed = new LinkedHashSet<>();
        if (table.getForeignKeys() == null) {
            table.setForeignKeys(new ArrayList<>());
        }
        for (ForeignKeySnapshot fk : table.getForeignKeys()) {
            if (fk.getColumns() == null) {
                continue;
            }
            for (String column : fk.getColumns()) {
                claimed.add(column.toLowerCase(Locale.ROOT));
            }
        }
        return claimed;
    }

    private static ForeignKeySnapshot fk(TableSnapshot child, String column, TableSnapshot parent, String refColumn) {
        ForeignKeySnapshot fk = new ForeignKeySnapshot();
        fk.setColumns(List.of(column));
        fk.setRefCatalog(child.getCatalog());
        fk.setRefSchema(parent.getSchema());
        fk.setRefTable(parent.getTable());
        fk.setRefColumns(List.of(refColumn));
        return fk;
    }
}
