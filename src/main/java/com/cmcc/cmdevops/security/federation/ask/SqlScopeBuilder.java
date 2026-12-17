package com.cmcc.cmdevops.security.federation.ask;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.DefinedView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard.Scope;

/**
 * 从当前 {@link BusinessContext} 构造 {@link SqlGuard.Scope}（表白名单 + 大表时间列）。
 */
public final class SqlScopeBuilder {

    private SqlScopeBuilder() {
    }

    public static Scope from(BusinessContext context) {
        return from(context, null);
    }

    /**
     * @param conceptTables 上游 {@code resolve_concept_tables} 出参；非空时以该映射为准，
     *                      不再回头读 {@link ConceptView#table()}，避免与解析节点双轨。
     */
    public static Scope from(BusinessContext context, Map<String, String> conceptTables) {
        Set<String> tables = new LinkedHashSet<>();
        Map<String, String> largeTables = new LinkedHashMap<>();
        if (context == null) {
            return new Scope(Set.of(), Map.of());
        }
        boolean useResolved = conceptTables != null && !conceptTables.isEmpty();
        for (ConceptView concept : context.concepts()) {
            String table = useResolved
                    ? conceptTables.getOrDefault(concept.name(), "")
                    : concept.table();
            add(tables, largeTables, table, concept.timeColumn(), concept.largeTable());
        }
        for (DefinedView defined : context.definedConcepts()) {
            add(tables, largeTables, defined.baseTable(), null, false);
        }
        return new Scope(Set.copyOf(tables), Map.copyOf(largeTables));
    }

    private static void add(
            Set<String> tables, Map<String, String> largeTables, String table, String timeColumn, boolean large) {
        if (table == null || table.isBlank()) {
            return;
        }
        String key = table.strip().toLowerCase(Locale.ROOT);
        tables.add(key);
        if (large && timeColumn != null && !timeColumn.isBlank()) {
            largeTables.put(key, timeColumn.strip());
        }
    }
}
