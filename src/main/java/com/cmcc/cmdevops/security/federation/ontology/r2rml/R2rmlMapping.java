package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.List;

/** 薄解析后的 TriplesMap。IRI 直接取 R2RML 中写好的值。 */
public record R2rmlMapping(List<TriplesMap> maps) {

    public record TriplesMap(
            String id,
            String tableName,
            String sqlQuery,
            String classIri,
            List<String> classIris,
            List<PredicateObject> properties) {

        public TriplesMap(
                String id,
                String tableName,
                String sqlQuery,
                String classIri,
                List<PredicateObject> properties) {
            this(id, tableName, sqlQuery, classIri, classIri == null ? List.of() : List.of(classIri), properties);
        }
    }

    public record PredicateObject(
            String predicateIri,
            boolean iriObject,
            String datatypeIri,
            String column,
            String parentMapId,
            List<Join> joins) {
    }

    public record Join(String child, String parent) {
    }
}
