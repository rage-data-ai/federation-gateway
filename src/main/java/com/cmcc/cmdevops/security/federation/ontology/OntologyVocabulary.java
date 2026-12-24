package com.cmcc.cmdevops.security.federation.ontology;

import java.util.regex.Pattern;

import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;

/**
 * 业务本体使用的命名空间与映射注解。
 * 业务实体放在 {@link #SOC}，物理映射等网关自定义注解放在 {@link #FED}。
 */
public final class OntologyVocabulary {

    public static final String SOC = "https://cmdevops.cmcc.com/ontology/soc#";
    public static final String FED = "https://cmdevops.cmcc.com/ontology/fed#";
    public static final String SKOS = "http://www.w3.org/2004/02/skos/core#";

    public static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    public static final Property ALT_LABEL = property(SKOS, "altLabel");

    /** 类 → 物理表 catalog.schema.table */
    public static final Property MAPPED_TABLE = property(FED, "mappedTable");
    /** 数据属性 → 列名 */
    public static final Property MAPPED_COLUMN = property(FED, "mappedColumn");
    /** 类上的时间列；带 {@link #LARGE_TABLE} 时查询必须过滤该列 */
    public static final Property TIME_COLUMN = property(FED, "timeColumn");
    public static final Property LARGE_TABLE = property(FED, "largeTable");
    /** 类 → 主题域名称。只有同主题域的类之间能建立关系 */
    public static final Property SUBJECT = property(FED, "subject");
    /** 对象属性的 Join：domain 表上的列 = range 表上的列 */
    public static final Property JOIN_FROM = property(FED, "joinFromColumn");
    public static final Property JOIN_TO = property(FED, "joinToColumn");
    public static final Property UNIT = property(FED, "unit");
    public static final Property IDENTIFIER = property(FED, "identifier");
    /** 数据属性 → 码值集合（一个 owl:Class，其个体即码值） */
    public static final Property CODE_LIST = property(FED, "codeList");
    public static final Property CODE_VALUE = property(FED, "codeValue");
    public static final Resource VALUE_SET = ResourceFactory.createResource(FED + "ValueSet");
    /** 派生概念中规则推理器无法表达的部分，例如聚合条件，用自然语言描述 */
    public static final Property DEFINITION_TEXT = property(FED, "definitionText");
    /** 可复用度量 / SQL 表达式（SELECT 片段），非 WHERE 条件 */
    public static final Property SQL_EXPRESSION = property(FED, "sqlExpression");
    /** 人工认证 / 已审定（对齐 Auto Ontology certify） */
    public static final Property CERTIFIED = property(FED, "certified");

    private OntologyVocabulary() {
    }

    public static String iri(String name) {
        if (name == null) {
            return null;
        }
        if (isAbsoluteIri(name)) {
            return name;
        }
        return SOC + name;
    }

    public static boolean isAbsoluteIri(String value) {
        return value != null && (value.startsWith("http://") || value.startsWith("https://") || value.startsWith("urn:"));
    }

    /**
     * 快照名字：IRI 以 {@link #SOC} 开头时取 base 之后的整段，否则用完整 IRI。
     * 生成 IRI 在 {@code #} 之后仍可含 {@code /}，不能只取最后一段。
     */
    public static String displayName(String iri) {
        if (iri == null) {
            return null;
        }
        if (iri.startsWith(SOC)) {
            return iri.substring(SOC.length());
        }
        return iri;
    }

    public static String localName(String iri) {
        return displayName(iri);
    }

    /** 手工元素用本地名；已是完整 IRI 或名字含 {@code /}、{@code #} 时按 IRI 解析。 */
    public static String resolveIri(String nameOrIri) {
        if (nameOrIri == null || nameOrIri.isBlank()) {
            return nameOrIri;
        }
        String value = nameOrIri.trim();
        if (isAbsoluteIri(value)) {
            return value;
        }
        return SOC + value;
    }

    public static boolean isManualName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    public static String requireName(String name, String what) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(what + " 名称只能用字母开头的字母、数字、下划线: " + name);
        }
        return name;
    }

    private static Property property(String ns, String local) {
        return ResourceFactory.createProperty(ns, local);
    }
}
