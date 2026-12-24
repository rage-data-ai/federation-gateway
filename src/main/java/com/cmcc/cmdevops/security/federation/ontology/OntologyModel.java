package com.cmcc.cmdevops.security.federation.ontology;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonAlias;

/**
 * 控制台、起草和智能体共用的本体视图。
 * {@code name} 是 base 之后的整段；{@code iri} 是完整 IRI。物理映射只写列名，表在所属类上。
 * domain / range / parent / inverse / base 引用完整 IRI。
 */
public final class OntologyModel {

    private OntologyModel() {
    }

    /**
     * @param subject 主题域。属性、码值、公理跟随所属概念；只有同主题域的概念之间能建立关系。
     *                为空表示未分主题域，未分主题域的概念之间也算同一组。
     */
    public record Concept(
            String name,
            String labelZh,
            String labelEn,
            List<String> aliases,
            String comment,
            String parent,
            String table,
            String timeColumn,
            boolean largeTable,
            String subject,
            boolean certified,
            String iri) {

        public Concept {
            iri = iri == null || iri.isBlank() ? OntologyVocabulary.resolveIri(name) : iri;
        }

        public Concept(String name, String labelZh, String labelEn, List<String> aliases, String comment,
                       String parent, String table, String timeColumn, boolean largeTable) {
            this(name, labelZh, labelEn, aliases, comment, parent, table, timeColumn, largeTable, null, false, null);
        }

        public Concept(String name, String labelZh, String labelEn, List<String> aliases, String comment,
                       String parent, String table, String timeColumn, boolean largeTable, String subject) {
            this(name, labelZh, labelEn, aliases, comment, parent, table, timeColumn, largeTable, subject, false, null);
        }

        public Concept(String name, String labelZh, String labelEn, List<String> aliases, String comment,
                       String parent, String table, String timeColumn, boolean largeTable, String subject,
                       boolean certified) {
            this(name, labelZh, labelEn, aliases, comment, parent, table, timeColumn, largeTable, subject, certified,
                    null);
        }

        public Concept withSubject(String subject) {
            return new Concept(name, labelZh, labelEn, aliases, comment, parent, table, timeColumn, largeTable, subject,
                    certified, iri);
        }

        public Concept withCertified(boolean certified) {
            return new Concept(name, labelZh, labelEn, aliases, comment, parent, table, timeColumn, largeTable, subject,
                    certified, iri);
        }
    }

    public record Attribute(
            String name,
            String labelZh,
            String labelEn,
            List<String> aliases,
            String comment,
            String domain,
            String datatype,
            String column,
            String unit,
            boolean identifier,
            String codeList,
            String iri) {

        public Attribute {
            iri = iri == null || iri.isBlank() ? OntologyVocabulary.resolveIri(name) : iri;
        }

        public Attribute(String name, String labelZh, String labelEn, List<String> aliases, String comment,
                         String domain, String datatype, String column, String unit, boolean identifier,
                         String codeList) {
            this(name, labelZh, labelEn, aliases, comment, domain, datatype, column, unit, identifier, codeList, null);
        }
    }

    public record Relation(
            String name,
            String labelZh,
            String labelEn,
            List<String> aliases,
            String comment,
            String domain,
            String range,
            String joinFrom,
            String joinTo,
            String inverse,
            boolean transitive,
            boolean functional,
            String iri) {

        public Relation {
            iri = iri == null || iri.isBlank() ? OntologyVocabulary.resolveIri(name) : iri;
        }

        public Relation(String name, String labelZh, String labelEn, List<String> aliases, String comment,
                        String domain, String range, String joinFrom, String joinTo, String inverse,
                        boolean transitive, boolean functional) {
            this(name, labelZh, labelEn, aliases, comment, domain, range, joinFrom, joinTo, inverse, transitive,
                    functional, null);
        }
    }

    public record Code(
            String name,
            String codeList,
            String value,
            String labelZh,
            String labelEn,
            List<String> aliases,
            String comment,
            String iri) {

        public Code {
            iri = iri == null || iri.isBlank() ? OntologyVocabulary.resolveIri(name) : iri;
        }

        public Code(String name, String codeList, String value, String labelZh, String labelEn, List<String> aliases,
                    String comment) {
            this(name, codeList, value, labelZh, labelEn, aliases, comment, null);
        }
    }

    /** operator 取 =、>、>=、<、<= */
    public record Condition(String attribute, String operator, String value) {
    }

    public record Axiom(
            String name,
            String labelZh,
            String labelEn,
            List<String> aliases,
            String comment,
            String base,
            List<Condition> conditions,
            String definitionText,
            /** 可复用 SQL 表达式（对齐 Auto Ontology SQL attributes），如 COUNT(*) / SUM(amount)；非过滤条件 */
            String sqlExpression,
            boolean certified,
            String iri) {

        public Axiom {
            iri = iri == null || iri.isBlank() ? OntologyVocabulary.resolveIri(name) : iri;
        }

        /** 兼容旧调用：无度量表达式 */
        public Axiom(
                String name,
                String labelZh,
                String labelEn,
                List<String> aliases,
                String comment,
                String base,
                List<Condition> conditions,
                String definitionText) {
            this(name, labelZh, labelEn, aliases, comment, base, conditions, definitionText, null, false, null);
        }

        public Axiom(
                String name,
                String labelZh,
                String labelEn,
                List<String> aliases,
                String comment,
                String base,
                List<Condition> conditions,
                String definitionText,
                String sqlExpression) {
            this(name, labelZh, labelEn, aliases, comment, base, conditions, definitionText, sqlExpression, false, null);
        }

        public Axiom(
                String name,
                String labelZh,
                String labelEn,
                List<String> aliases,
                String comment,
                String base,
                List<Condition> conditions,
                String definitionText,
                String sqlExpression,
                boolean certified) {
            this(name, labelZh, labelEn, aliases, comment, base, conditions, definitionText, sqlExpression, certified,
                    null);
        }

        public Axiom withCertified(boolean certified) {
            return new Axiom(name, labelZh, labelEn, aliases, comment, base, conditions, definitionText,
                    sqlExpression, certified, iri);
        }
    }

    public record Snapshot(
            List<Concept> concepts,
            List<Attribute> attributes,
            List<Relation> relations,
            List<Code> codes,
            @JsonAlias("definedConcepts")
            List<Axiom> axioms) {
    }
}
