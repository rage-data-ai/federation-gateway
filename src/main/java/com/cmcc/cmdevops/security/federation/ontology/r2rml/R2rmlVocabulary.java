package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;

/** R2RML 词汇，对应 W3C R2RML。 */
public final class R2rmlVocabulary {

    public static final String NS = "http://www.w3.org/ns/r2rml#";

    public static final Resource TRIPLES_MAP = resource("TriplesMap");
    public static final Property LOGICAL_TABLE = property("logicalTable");
    public static final Property TABLE_NAME = property("tableName");
    public static final Property SQL_QUERY = property("sqlQuery");
    public static final Property SUBJECT_MAP = property("subjectMap");
    public static final Property PREDICATE_OBJECT_MAP = property("predicateObjectMap");
    public static final Property PREDICATE = property("predicate");
    public static final Property PREDICATE_MAP = property("predicateMap");
    public static final Property OBJECT_MAP = property("objectMap");
    public static final Property OBJECT = property("object");
    public static final Property CONSTANT = property("constant");
    public static final Property COLUMN = property("column");
    public static final Property TEMPLATE = property("template");
    public static final Property CLASS = property("class");
    public static final Property DATATYPE = property("datatype");
    public static final Property TERM_TYPE = property("termType");
    public static final Resource IRI = resource("IRI");
    public static final Resource BLANK_NODE = resource("BlankNode");
    public static final Resource LITERAL = resource("Literal");
    public static final Property PARENT_TRIPLES_MAP = property("parentTriplesMap");
    public static final Property JOIN_CONDITION = property("joinCondition");
    public static final Property CHILD = property("child");
    public static final Property PARENT = property("parent");

    private R2rmlVocabulary() {
    }

    private static Resource resource(String local) {
        return ResourceFactory.createResource(NS + local);
    }

    private static Property property(String local) {
        return ResourceFactory.createProperty(NS, local);
    }
}
