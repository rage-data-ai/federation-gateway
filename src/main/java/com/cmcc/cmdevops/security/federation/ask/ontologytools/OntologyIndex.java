package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Axiom;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

/**
 * 按完整 IRI 建索引。按名字查找时若重名则返回全部候选；唯一名字仍可当作键，兼容手工本体。
 */
public final class OntologyIndex {

    public final Map<String, Concept> concepts;
    public final Map<String, Attribute> attributes;
    public final Map<String, Relation> relations;
    public final Map<String, Axiom> defined;
    public final Map<String, Code> codes;
    private final List<Attribute> attributeList;

    private final Map<String, List<Concept>> conceptsByName;
    private final Map<String, List<Attribute>> attributesByName;
    private final Map<String, List<Relation>> relationsByName;
    private final Map<String, List<Axiom>> definedByName;
    private final Map<String, List<Code>> codesByName;

    public OntologyIndex(Snapshot snapshot) {
        concepts = byIri(snapshot.concepts(), Concept::iri);
        attributes = byIri(snapshot.attributes(), Attribute::iri);
        relations = byIri(snapshot.relations(), Relation::iri);
        defined = byIri(snapshot.axioms(), Axiom::iri);
        codes = byIri(snapshot.codes(), Code::iri);
        conceptsByName = byName(snapshot.concepts(), Concept::name);
        attributesByName = byName(snapshot.attributes(), Attribute::name);
        relationsByName = byName(snapshot.relations(), Relation::name);
        definedByName = byName(snapshot.axioms(), Axiom::name);
        codesByName = byName(snapshot.codes(), Code::name);
        attributeList = snapshot.attributes() == null ? List.of() : snapshot.attributes();
        putUniqueNames(concepts, conceptsByName);
        putUniqueNames(attributes, attributesByName);
        putUniqueNames(relations, relationsByName);
        putUniqueNames(defined, definedByName);
        putUniqueNames(codes, codesByName);
    }

    public List<Concept> conceptsNamed(String name) {
        return conceptsByName.getOrDefault(name, List.of());
    }

    public List<Attribute> attributesNamed(String name) {
        return attributesByName.getOrDefault(name, List.of());
    }

    public List<Relation> relationsNamed(String name) {
        return relationsByName.getOrDefault(name, List.of());
    }

    public Concept concept(String key) {
        if (key == null) {
            return null;
        }
        Concept byIri = concepts.get(key);
        if (byIri != null) {
            return byIri;
        }
        Concept resolved = concepts.get(OntologyVocabulary.resolveIri(key));
        if (resolved != null) {
            return resolved;
        }
        List<Concept> named = conceptsNamed(key);
        return named.size() == 1 ? named.get(0) : null;
    }

    public Attribute attribute(String key) {
        if (key == null) {
            return null;
        }
        Attribute byIri = attributes.get(key);
        if (byIri != null) {
            return byIri;
        }
        Attribute resolved = attributes.get(OntologyVocabulary.resolveIri(key));
        if (resolved != null) {
            return resolved;
        }
        List<Attribute> named = attributesNamed(key);
        return named.size() == 1 ? named.get(0) : null;
    }

    public Relation relation(String key) {
        if (key == null) {
            return null;
        }
        Relation byIri = relations.get(key);
        if (byIri != null) {
            return byIri;
        }
        Relation resolved = relations.get(OntologyVocabulary.resolveIri(key));
        if (resolved != null) {
            return resolved;
        }
        List<Relation> named = relationsNamed(key);
        return named.size() == 1 ? named.get(0) : null;
    }

    public boolean same(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        if (left.equals(right)) {
            return true;
        }
        return OntologyVocabulary.resolveIri(left).equals(OntologyVocabulary.resolveIri(right));
    }

    /** 码值集合只属于一个概念的一个属性（由本体仓库保证）。 */
    public Attribute codeOwner(String codeList) {
        if (codeList == null) {
            return null;
        }
        return attributes.values().stream()
                .filter(attribute -> codeList.equals(attribute.codeList()))
                .findFirst()
                .orElse(null);
    }

    public String kindOf(String name) {
        if (concept(name) != null) {
            return "concept";
        }
        if (attribute(name) != null) {
            return "attribute";
        }
        if (relation(name) != null) {
            return "relation";
        }
        if (defined.containsKey(name) || defined.containsKey(OntologyVocabulary.resolveIri(name))
                || unique(definedByName.get(name)) != null) {
            return "defined";
        }
        if (codes.containsKey(name) || codes.containsKey(OntologyVocabulary.resolveIri(name))
                || unique(codesByName.get(name)) != null) {
            return "code";
        }
        return null;
    }

    public String conceptFor(String name) {
        Concept concept = concept(name);
        if (concept != null) {
            return concept.name();
        }
        Axiom d = defined.get(name);
        if (d == null) {
            d = defined.get(OntologyVocabulary.resolveIri(name));
        }
        if (d == null) {
            d = unique(definedByName.get(name));
        }
        if (d == null || d.base() == null) {
            return null;
        }
        Concept base = concept(d.base());
        return base == null ? d.base() : base.name();
    }

    public String labelOf(String name) {
        Concept concept = concept(name);
        if (concept != null) {
            return com.cmcc.cmdevops.security.federation.ask.AskLabels.concept(concept, attributeList);
        }
        Attribute attribute = attribute(name);
        if (attribute != null) {
            return attribute.labelZh();
        }
        Relation relation = relation(name);
        if (relation != null) {
            return relation.labelZh();
        }
        Axiom definedConcept = defined.get(name);
        if (definedConcept == null) {
            definedConcept = unique(definedByName.get(name));
        }
        if (definedConcept != null) {
            return definedConcept.labelZh();
        }
        Code code = codes.get(name);
        if (code == null) {
            code = unique(codesByName.get(name));
        }
        return code == null ? null : code.labelZh();
    }

    private static <T> T unique(List<T> items) {
        return items != null && items.size() == 1 ? items.get(0) : null;
    }

    private static <T> Map<String, T> byIri(List<T> items, Function<T, String> iri) {
        Map<String, T> map = new LinkedHashMap<>();
        items.forEach(item -> map.put(iri.apply(item), item));
        return map;
    }

    private static <T> Map<String, List<T>> byName(List<T> items, Function<T, String> name) {
        Map<String, List<T>> map = new LinkedHashMap<>();
        items.forEach(item -> map.computeIfAbsent(name.apply(item), ignored -> new ArrayList<>()).add(item));
        return map;
    }

    private static <T> void putUniqueNames(Map<String, T> index, Map<String, List<T>> named) {
        named.forEach((name, list) -> {
            if (list.size() == 1 && name != null && !index.containsKey(name)) {
                index.put(name, list.get(0));
            }
        });
    }
}
