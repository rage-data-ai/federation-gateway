package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.List;

/** R2RML 生成 / 导入结果 diff。 */
public record R2rmlDiff(List<Item> items) {

    public record Item(String op, String table, String iri, String reason) {

        public static Item added(String table, String iri) {
            return new Item("added", table, iri, null);
        }

        public static Item skipped(String table, String reason) {
            return new Item("skipped", table, null, reason);
        }

        public static Item overwritten(String table, String iri) {
            return new Item("overwritten", table, iri, null);
        }

        public static Item note(String table, String reason) {
            return new Item("note", table, null, reason);
        }
    }
}
