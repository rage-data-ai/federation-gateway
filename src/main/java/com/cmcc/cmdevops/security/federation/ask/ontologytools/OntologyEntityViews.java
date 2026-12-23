package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools.AttributeView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.CodeView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.DefinedView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.RelationView;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Condition;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.DefinedConcept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlTemplates;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

/** Builds tool-facing views of ontology entities. */
public final class OntologyEntityViews {

    private static final Set<String> TEXT_TYPES = Set.of("string", "date", "dateTime");

    private final OntologyQueryService queryService;

    public OntologyEntityViews(OntologyQueryService queryService) {
        this.queryService = queryService;
    }

    public ConceptView conceptView(OntologyIndex index, String name) {
        Concept concept = index.concept(name);
        String conceptIri = concept == null ? OntologyVocabulary.resolveIri(name) : concept.iri();
        List<AttributeView> attributes = index.attributes.values().stream()
                .filter(attribute -> index.same(conceptIri, attribute.domain()))
                .map(attribute -> attributeView(index, attribute))
                .toList();
        // 关系邻域走 SPARQL（查 OWL），Snapshot 仅作回退。
        List<String> related = relatedViaSparql(concept == null ? name : concept.name());
        if (related.isEmpty()) {
            related = index.relations.values().stream()
                    .filter(relation -> index.same(conceptIri, relation.domain()) || index.same(conceptIri, relation.range()))
                    .map(Relation::name)
                    .toList();
        }
        List<String> derived = index.defined.values().stream()
                .filter(defined -> index.same(conceptIri, defined.base()))
                .map(DefinedConcept::name)
                .toList();
        return new ConceptView(concept.name(), concept.labelZh(), concept.aliases(), concept.comment(), concept.parent(),
                subConcepts(name), concept.table(), concept.timeColumn(), concept.largeTable(), concept.certified(),
                attributes, related, derived);
    }

    public List<String> subConcepts(String name) {
        return queryService.select(OntologySparqlTemplates.classHierarchy(name), true).rows().stream()
                .filter(row -> row.size() >= 2 && "child".equals(row.get(0)))
                .map(row -> OntologyVocabulary.displayName(row.get(1)))
                .toList();
    }

    public List<String> relatedViaSparql(String name) {
        return queryService.select(OntologySparqlTemplates.classRelationships(name), true).rows().stream()
                .filter(row -> !row.isEmpty())
                .map(row -> OntologyVocabulary.displayName(row.get(0)))
                .distinct()
                .toList();
    }

    /** 以 SPARQL 取该类上的数据类型属性本地名。 */
    public List<String> attributesViaSparql(String name) {
        return queryService.select(OntologySparqlTemplates.classAttributes(name), true).rows().stream()
                .filter(row -> !row.isEmpty())
                .map(row -> OntologyVocabulary.displayName(row.get(0)))
                .distinct()
                .toList();
    }

    public static CodeView codeView(OntologyIndex index, Code code) {
        Attribute owner = index.codeOwner(code.codeList());
        Concept ownerConcept = owner == null ? null : index.concept(owner.domain());
        return new CodeView(code.name(), code.codeList(), code.value(), code.labelZh(), code.aliases(),
                ownerConcept == null ? (owner == null ? null : owner.domain()) : ownerConcept.name(),
                owner == null ? null : owner.name(),
                owner == null ? null : owner.column());
    }

    public static AttributeView attributeView(OntologyIndex index, Attribute attribute) {
        List<CodeView> codes = attribute.codeList() == null ? List.of() : index.codes.values().stream()
                .filter(code -> attribute.codeList().equals(code.codeList()))
                .map(code -> codeView(index, code))
                .toList();
        Concept domain = index.concept(attribute.domain());
        return new AttributeView(attribute.name(), attribute.labelZh(), attribute.aliases(), attribute.comment(),
                domain == null ? attribute.domain() : domain.name(), attribute.column(), attribute.datatype(),
                attribute.unit(), attribute.identifier(), attribute.codeList(), codes);
    }

    public static RelationView relationView(OntologyIndex index, Relation relation) {
        Concept domain = index.concept(relation.domain());
        Concept range = index.concept(relation.range());
        Relation inverse = relation.inverse() == null ? null : index.relation(relation.inverse());
        return new RelationView(relation.name(), relation.labelZh(), relation.aliases(), relation.comment(),
                domain == null ? relation.domain() : domain.name(),
                range == null ? relation.range() : range.name(),
                OntologyPathFinder.joinText(index, relation),
                inverse == null ? relation.inverse() : inverse.name(),
                relation.transitive(), relation.functional());
    }

    public static DefinedView definedView(OntologyIndex index, DefinedConcept defined) {
        List<String> readable = new ArrayList<>();
        List<String> sql = new ArrayList<>();
        for (Condition condition : defined.conditions()) {
            Attribute attribute = index.attribute(condition.attribute());
            String label = attribute == null || attribute.labelZh() == null ? condition.attribute() : attribute.labelZh();
            readable.add(label + " " + condition.operator() + " " + condition.value());
            if (attribute != null && attribute.column() != null) {
                boolean text = TEXT_TYPES.contains(Objects.toString(attribute.datatype(), "string"));
                String value = text ? "'" + condition.value().replace("'", "''") + "'" : condition.value();
                sql.add(attribute.column() + " " + condition.operator() + " " + value);
            }
        }
        Concept base = index.concept(defined.base());
        return new DefinedView(defined.name(), defined.labelZh(), defined.aliases(), defined.comment(),
                base == null ? defined.base() : base.name(),
                base == null ? null : base.table(), readable,
                sql.isEmpty() ? null : String.join(" AND ", sql), defined.definitionText(), defined.sqlExpression(),
                defined.certified());
    }
}
