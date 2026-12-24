package com.cmcc.cmdevops.security.federation.ontology;

/**
 * 问数对齐 Stardog Voicebox 后半段：概念对齐之后，用 SPARQL 查 OWL 仓库取 TBox 邻域。
 * 业务实例仍走联邦 SQL，不在此查 ABox 行数据。
 */
public final class OntologySparqlTemplates {

    private OntologySparqlTemplates() {
    }

    /** 某类的直接父类、子类。 */
    public static String classHierarchy(String localName) {
        String iri = OntologyVocabulary.resolveIri(localName);
        return """
                PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
                PREFIX owl: <http://www.w3.org/2002/07/owl#>
                SELECT ?rel ?other WHERE {
                  {
                    <%s> rdfs:subClassOf ?other .
                    BIND("parent" AS ?rel)
                  } UNION {
                    ?other rdfs:subClassOf <%s> .
                    BIND("child" AS ?rel)
                  }
                  FILTER(isIRI(?other) && ?other != <%s>
                    && STRSTARTS(STR(?other), "%s"))
                } ORDER BY ?rel ?other
                """.formatted(iri, iri, iri, OntologyVocabulary.SOC);
    }

    /** 以该类为 domain 或 range 的对象属性。 */
    public static String classRelationships(String localName) {
        String iri = OntologyVocabulary.resolveIri(localName);
        return """
                PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
                PREFIX owl: <http://www.w3.org/2002/07/owl#>
                SELECT ?prop ?role ?peer WHERE {
                  ?prop a owl:ObjectProperty .
                  {
                    ?prop rdfs:domain <%s> .
                    OPTIONAL { ?prop rdfs:range ?peer }
                    BIND("out" AS ?role)
                  } UNION {
                    ?prop rdfs:range <%s> .
                    OPTIONAL { ?prop rdfs:domain ?peer }
                    BIND("in" AS ?role)
                  }
                  FILTER(STRSTARTS(STR(?prop), "%s"))
                } ORDER BY ?role ?prop
                """.formatted(iri, iri, OntologyVocabulary.SOC);
    }

    /** 以该类为 domain 的数据类型属性。 */
    public static String classAttributes(String localName) {
        String iri = OntologyVocabulary.resolveIri(localName);
        return """
                PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
                PREFIX owl: <http://www.w3.org/2002/07/owl#>
                SELECT ?prop ?range WHERE {
                  ?prop a owl:DatatypeProperty ;
                        rdfs:domain <%s> .
                  OPTIONAL { ?prop rdfs:range ?range }
                  FILTER(STRSTARTS(STR(?prop), "%s"))
                } ORDER BY ?prop
                """.formatted(iri, OntologyVocabulary.SOC);
    }

    /**
     * Query Builder / 邻域扩展开：一次取出某类的层级、关系、属性（TBox）。
     * section ∈ hierarchy | relationship | attribute
     */
    public static String classNeighborhood(String localName) {
        String iri = OntologyVocabulary.resolveIri(localName);
        String ns = OntologyVocabulary.SOC;
        return """
                PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
                PREFIX owl: <http://www.w3.org/2002/07/owl#>
                SELECT ?section ?item ?extra WHERE {
                  {
                    <%s> rdfs:subClassOf ?item .
                    BIND("hierarchy" AS ?section)
                    BIND("parent" AS ?extra)
                    FILTER(isIRI(?item) && STRSTARTS(STR(?item), "%s"))
                  } UNION {
                    ?item rdfs:subClassOf <%s> .
                    BIND("hierarchy" AS ?section)
                    BIND("child" AS ?extra)
                    FILTER(isIRI(?item) && STRSTARTS(STR(?item), "%s"))
                  } UNION {
                    ?item a owl:ObjectProperty ; rdfs:domain <%s> .
                    OPTIONAL { ?item rdfs:range ?extra }
                    BIND("relationship" AS ?section)
                    FILTER(STRSTARTS(STR(?item), "%s"))
                  } UNION {
                    ?item a owl:ObjectProperty ; rdfs:range <%s> .
                    OPTIONAL { ?item rdfs:domain ?extra }
                    BIND("relationship" AS ?section)
                    FILTER(STRSTARTS(STR(?item), "%s"))
                  } UNION {
                    ?item a owl:DatatypeProperty ; rdfs:domain <%s> .
                    OPTIONAL { ?item rdfs:range ?extra }
                    BIND("attribute" AS ?section)
                    FILTER(STRSTARTS(STR(?item), "%s"))
                  }
                } ORDER BY ?section ?item
                """.formatted(iri, ns, iri, ns, iri, ns, iri, ns, iri, ns);
    }

    /**
     * 依赖公理的示意查询：列出声明了 owl:inverseOf 的对象属性对（开 reasoning 时可看到对称方向）。
     */
    public static String inverseProperties() {
        return """
                PREFIX owl: <http://www.w3.org/2002/07/owl#>
                SELECT ?prop ?inverse WHERE {
                  ?prop owl:inverseOf ?inverse .
                  FILTER(STRSTARTS(STR(?prop), "%s"))
                } ORDER BY ?prop
                """.formatted(OntologyVocabulary.SOC);
    }

    /**
     * Builder：从种子类 + 选定关系/属性拼 SELECT（仍查 TBox 声明，不查业务行）。
     */
    public static String builderSelect(String seedClass, java.util.List<String> relations, java.util.List<String> attributes) {
        String seed = OntologyVocabulary.resolveIri(seedClass);
        StringBuilder where = new StringBuilder();
        where.append("  BIND(<").append(seed).append("> AS ?seedClass)\n");
        if (relations != null) {
            int i = 0;
            for (String rel : relations) {
                if (rel == null || rel.isBlank()) {
                    continue;
                }
                String var = "?rel" + (i++);
                where.append("  OPTIONAL { <")
                        .append(OntologyVocabulary.resolveIri(rel.trim()))
                        .append("> rdfs:domain ?seedClass . BIND(<")
                        .append(OntologyVocabulary.resolveIri(rel.trim()))
                        .append("> AS ")
                        .append(var)
                        .append(") }\n");
            }
        }
        if (attributes != null) {
            int i = 0;
            for (String attr : attributes) {
                if (attr == null || attr.isBlank()) {
                    continue;
                }
                String var = "?attr" + (i++);
                where.append("  OPTIONAL { <")
                        .append(OntologyVocabulary.resolveIri(attr.trim()))
                        .append("> rdfs:domain ?seedClass . BIND(<")
                        .append(OntologyVocabulary.resolveIri(attr.trim()))
                        .append("> AS ")
                        .append(var)
                        .append(") }\n");
            }
        }
        where.append("  OPTIONAL {\n")
                .append("    { <").append(seed).append("> rdfs:subClassOf ?parent }\n")
                .append("    UNION { ?child rdfs:subClassOf <").append(seed).append("> }\n")
                .append("  }\n");
        return """
                PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
                PREFIX owl: <http://www.w3.org/2002/07/owl#>
                SELECT * WHERE {
                %s}
                """.formatted(where);
    }
}
