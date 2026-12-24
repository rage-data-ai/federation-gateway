package com.cmcc.cmdevops.security.federation.ask;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.AxiomView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard.Scope;

/**
 * 从当前 {@link BusinessContext} 构造 {@link SqlGuard.Scope}（表白名单 + 大表时间列）。
 */
public final class SqlScopeBuilder {

    private SqlScopeBuilder() {
    }

    public static Scope from(BusinessContext context) {
        Set<String> tables = new LinkedHashSet<>();
        Map<String, String> largeTables = new LinkedHashMap<>();
        if (context == null) {
            return new Scope(Set.of(), Map.of());
        }
        for (ConceptView concept : context.concepts()) {
            add(tables, largeTables, concept.table(), concept.timeColumn(), concept.largeTable());
        }
        for (AxiomView defined : context.axioms()) {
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
