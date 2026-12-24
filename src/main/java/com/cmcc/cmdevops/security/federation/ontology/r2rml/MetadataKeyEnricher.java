package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import com.cmcc.cmdevops.security.federation.catalog.CatalogRecord;
import com.cmcc.cmdevops.security.federation.catalog.CatalogRegistry;
import com.cmcc.cmdevops.security.federation.engine.QueryExecutor;
import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.ForeignKeySnapshot;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;

/**
 * 已采集元数据目前只存列。生成关系和主键映射前，从源库补齐主键和声明外键。
 * Trino 的 information_schema 不含 MySQL {@code column_key}，主键和外键走源库原生查询。
 */
@Component
public class MetadataKeyEnricher {

    private final QueryExecutor queries;
    private final CatalogRegistry catalogs;

    public MetadataKeyEnricher(QueryExecutor queries, CatalogRegistry catalogs) {
        this.queries = queries;
        this.catalogs = catalogs;
    }

    public List<TableSnapshot> copyAndEnrich(List<TableSnapshot> tables) {
        List<TableSnapshot> copies = new ArrayList<>();
        for (TableSnapshot table : tables) {
            copies.add(copy(table));
        }
        if (copies.isEmpty()) {
            return copies;
        }
        String catalog = copies.get(0).getCatalog();
        String schema = copies.get(0).getSchema();
        CatalogRecord record = catalogs.get(catalog);
        String type = record == null || record.getType() == null ? "" : record.getType().toLowerCase(Locale.ROOT);
        try {
            if ("clickhouse".equals(type)) {
                fillClickhouseKeys(catalog, schema, copies);
            } else if ("postgresql".equals(type) || "postgres".equals(type)) {
                fillNativeKeys(catalog, schema, copies, postgresPkSql(schema), postgresFkSql(schema));
            } else {
                fillNativeKeys(catalog, schema, copies, mysqlPkSql(schema), mysqlFkSql(schema));
            }
        } catch (RuntimeException ignored) {
            try {
                fillStandardKeys(catalog, schema, copies);
            } catch (RuntimeException ignoredAgain) {
                // 源库暂时不可用时仍可用列名推断关系
            }
        }
        try {
            fillComments(catalog, schema, type, copies);
        } catch (RuntimeException ignored) {
            // 注释读不到时仍用表名和列名
        }
        return copies;
    }

    @SuppressFBWarnings(
            value = "SQL_NONCONSTANT_STRING_PASSED_TO_EXECUTE",
            justification = "Trino discovery SQL has no bind API here; catalog/schema are sanitized by quote()/escape()")
    private void fillComments(String catalog, String schema, String type, List<TableSnapshot> tables) {
        Map<String, TableSnapshot> byName = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            byName.put(table.getTable().toLowerCase(Locale.ROOT), table);
        }
        String tableSql;
        String columnSql;
        if ("clickhouse".equals(type)) {
            tableSql = "SELECT name, comment FROM " + quote(catalog) + ".system.tables WHERE database = '"
                    + escape(schema) + "'";
            columnSql = "SELECT table, name, comment FROM " + quote(catalog) + ".system.columns WHERE database = '"
                    + escape(schema) + "'";
            applyTableComments(byName, queries.execute(tableSql, 20_000));
            applyColumnComments(byName, queries.execute(columnSql, 50_000));
            return;
        }
        if ("postgresql".equals(type) || "postgres".equals(type)) {
            tableSql = "SELECT c.relname, obj_description(c.oid) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = '" + escape(schema)
                    + "' AND c.relkind = 'r'";
            columnSql = "SELECT c.relname, a.attname, col_description(c.oid, a.attnum) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "JOIN pg_attribute a ON a.attrelid = c.oid WHERE n.nspname = '" + escape(schema)
                    + "' AND c.relkind = 'r' AND a.attnum > 0 AND NOT a.attisdropped";
        } else {
            tableSql = "SELECT table_name, table_comment FROM information_schema.tables WHERE table_schema = '"
                    + escape(schema) + "'";
            columnSql = "SELECT table_name, column_name, column_comment FROM information_schema.columns WHERE table_schema = '"
                    + escape(schema) + "'";
        }
        applyTableComments(byName, queries.execute(nativeQuery(catalog, tableSql), 20_000));
        applyColumnComments(byName, queries.execute(nativeQuery(catalog, columnSql), 50_000));
    }

    private static void applyTableComments(Map<String, TableSnapshot> byName, QueryResponse.ResultSetData data) {
        for (List<Object> row : data.rows()) {
            TableSnapshot table = byName.get(text(row, 0).toLowerCase(Locale.ROOT));
            String comment = text(row, 1).trim();
            if (table != null && !comment.isBlank()) {
                table.setComment(comment);
            }
        }
    }

    private static void applyColumnComments(Map<String, TableSnapshot> byName, QueryResponse.ResultSetData data) {
        for (List<Object> row : data.rows()) {
            TableSnapshot table = byName.get(text(row, 0).toLowerCase(Locale.ROOT));
            if (table == null || table.getColumns() == null) {
                continue;
            }
            String column = text(row, 1);
            String comment = text(row, 2).trim();
            if (comment.isBlank()) {
                continue;
            }
            for (ColumnSnapshot item : table.getColumns()) {
                if (item.getName() != null && item.getName().equalsIgnoreCase(column)) {
                    item.setComment(comment);
                    break;
                }
            }
        }
    }

    private void fillNativeKeys(
            String catalog, String schema, List<TableSnapshot> tables, String pkSql, String fkSql) {
        Map<String, TableSnapshot> byName = index(tables);
        QueryResponse.ResultSetData pks = queries.execute(nativeQuery(catalog, pkSql), 20_000);
        for (List<Object> row : pks.rows()) {
            TableSnapshot table = byName.get(text(row, 0).toLowerCase(Locale.ROOT));
            if (table != null && !text(row, 1).isBlank()) {
                table.getPrimaryKey().add(text(row, 1));
            }
        }
        QueryResponse.ResultSetData fks = queries.execute(nativeQuery(catalog, fkSql), 20_000);
        Map<String, ForeignKeySnapshot> grouped = new LinkedHashMap<>();
        for (List<Object> row : fks.rows()) {
            TableSnapshot table = byName.get(text(row, 0).toLowerCase(Locale.ROOT));
            if (table == null) {
                continue;
            }
            String group = table.getTable() + "|" + text(row, 3) + "|" + text(row, 2);
            ForeignKeySnapshot fk = grouped.computeIfAbsent(group, ignored -> {
                ForeignKeySnapshot created = new ForeignKeySnapshot();
                created.setRefCatalog(catalog);
                created.setRefSchema(blank(text(row, 2)) ? schema : text(row, 2));
                created.setRefTable(text(row, 3));
                table.getForeignKeys().add(created);
                return created;
            });
            fk.getColumns().add(text(row, 1));
            fk.getRefColumns().add(text(row, 4));
        }
    }

    private void fillStandardKeys(String catalog, String schema, List<TableSnapshot> tables) {
        Map<String, TableSnapshot> byName = index(tables);
        QueryResponse.ResultSetData pks = queries.execute(
                "SELECT tc.table_name, kcu.column_name FROM " + quote(catalog)
                        + ".information_schema.table_constraints tc JOIN " + quote(catalog)
                        + ".information_schema.key_column_usage kcu ON tc.constraint_name = kcu.constraint_name "
                        + "AND tc.table_schema = kcu.table_schema AND tc.table_name = kcu.table_name "
                        + "WHERE tc.table_schema = '" + escape(schema) + "' AND tc.constraint_type = 'PRIMARY KEY' "
                        + "ORDER BY tc.table_name, kcu.ordinal_position",
                20_000);
        for (List<Object> row : pks.rows()) {
            TableSnapshot table = byName.get(text(row, 0).toLowerCase(Locale.ROOT));
            if (table != null && !text(row, 1).isBlank()) {
                table.getPrimaryKey().add(text(row, 1));
            }
        }
    }

    private void fillClickhouseKeys(String catalog, String schema, List<TableSnapshot> tables) {
        Map<String, TableSnapshot> byName = index(tables);
        QueryResponse.ResultSetData pks = queries.execute(
                "SELECT name, primary_key FROM " + quote(catalog)
                        + ".system.tables WHERE database = '" + escape(schema) + "'",
                20_000);
        for (List<Object> row : pks.rows()) {
            TableSnapshot table = byName.get(text(row, 0).toLowerCase(Locale.ROOT));
            if (table == null) {
                continue;
            }
            for (String part : text(row, 1).split(",")) {
                String column = part.trim();
                if (!column.isBlank()) {
                    table.getPrimaryKey().add(column);
                }
            }
        }
    }

    static TableSnapshot copy(TableSnapshot source) {
        TableSnapshot copy = new TableSnapshot();
        copy.setCatalog(source.getCatalog());
        copy.setSchema(source.getSchema());
        copy.setTable(source.getTable());
        copy.setComment(source.getComment());
        copy.setCollectedAt(source.getCollectedAt());
        List<ColumnSnapshot> columns = new ArrayList<>();
        if (source.getColumns() != null) {
            for (ColumnSnapshot column : source.getColumns()) {
                columns.add(new ColumnSnapshot(column.getName(), column.getType(), column.getComment()));
            }
        }
        copy.setColumns(columns);
        copy.setPrimaryKey(source.getPrimaryKey() == null ? new ArrayList<>() : new ArrayList<>(source.getPrimaryKey()));
        List<ForeignKeySnapshot> fks = new ArrayList<>();
        if (source.getForeignKeys() != null) {
            for (ForeignKeySnapshot fk : source.getForeignKeys()) {
                ForeignKeySnapshot cloned = new ForeignKeySnapshot();
                cloned.setColumns(new ArrayList<>(fk.getColumns()));
                cloned.setRefCatalog(fk.getRefCatalog());
                cloned.setRefSchema(fk.getRefSchema());
                cloned.setRefTable(fk.getRefTable());
                cloned.setRefColumns(new ArrayList<>(fk.getRefColumns()));
                fks.add(cloned);
            }
        }
        copy.setForeignKeys(fks);
        return copy;
    }

    private static String mysqlPkSql(String schema) {
        return "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = '"
                + escape(schema) + "' AND column_key = 'PRI' ORDER BY table_name, ordinal_position";
    }

    private static String mysqlFkSql(String schema) {
        return "SELECT table_name, column_name, referenced_table_schema, referenced_table_name, referenced_column_name "
                + "FROM information_schema.key_column_usage WHERE table_schema = '" + escape(schema)
                + "' AND referenced_table_name IS NOT NULL ORDER BY table_name, constraint_name, ordinal_position";
    }

    private static String postgresPkSql(String schema) {
        return "SELECT tc.table_name, kcu.column_name FROM information_schema.table_constraints tc "
                + "JOIN information_schema.key_column_usage kcu ON tc.constraint_name = kcu.constraint_name "
                + "AND tc.table_schema = kcu.table_schema AND tc.table_name = kcu.table_name "
                + "WHERE tc.table_schema = '" + escape(schema) + "' AND tc.constraint_type = 'PRIMARY KEY' "
                + "ORDER BY tc.table_name, kcu.ordinal_position";
    }

    private static String postgresFkSql(String schema) {
        return "SELECT kcu.table_name, kcu.column_name, ccu.table_schema, ccu.table_name, ccu.column_name "
                + "FROM information_schema.table_constraints tc "
                + "JOIN information_schema.key_column_usage kcu ON tc.constraint_name = kcu.constraint_name "
                + "AND tc.table_schema = kcu.table_schema "
                + "JOIN information_schema.constraint_column_usage ccu ON ccu.constraint_name = tc.constraint_name "
                + "AND ccu.table_schema = tc.table_schema "
                + "WHERE tc.table_schema = '" + escape(schema) + "' AND tc.constraint_type = 'FOREIGN KEY' "
                + "ORDER BY kcu.table_name, kcu.ordinal_position";
    }

    private static String nativeQuery(String catalog, String sql) {
        return "SELECT * FROM TABLE(" + quote(catalog) + ".system.query(query => '" + escape(sql) + "'))";
    }

    private static Map<String, TableSnapshot> index(List<TableSnapshot> tables) {
        Map<String, TableSnapshot> byName = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            table.setPrimaryKey(new ArrayList<>());
            table.setForeignKeys(new ArrayList<>());
            byName.put(table.getTable().toLowerCase(Locale.ROOT), table);
        }
        return byName;
    }

    private static String quote(String name) {
        if (name != null && name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private static String text(List<Object> row, int index) {
        if (row == null || index >= row.size() || row.get(index) == null) {
            return "";
        }
        return String.valueOf(row.get(index));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
