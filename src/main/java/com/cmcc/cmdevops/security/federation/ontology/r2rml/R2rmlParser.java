package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;

/**
 * 用 Jena 读取 R2RML，再薄解析 TriplesMap、逻辑表、subject map、predicate-object map 和引用映射。
 * {@code rr:class} 展开为常量 {@code rdf:type}。
 */
public final class R2rmlParser {

    private R2rmlParser() {
    }

    public static R2rmlMapping parse(String r2rml) {
        if (r2rml == null || r2rml.isBlank()) {
            throw new IllegalArgumentException("R2RML 不能为空");
        }
        Model model = ModelFactory.createDefaultModel();
        try {
            model.read(new StringReader(r2rml), null, "TTL");
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("无法解析 R2RML: " + e.getMessage(), e);
        }
        List<R2rmlMapping.TriplesMap> maps = new ArrayList<>();
        model.listSubjectsWithProperty(RDF.type, R2rmlVocabulary.TRIPLES_MAP).forEachRemaining(subject -> {
            maps.add(readMap(model, subject));
        });
        if (maps.isEmpty()) {
            // 有的映射省略 rdf:type rr:TriplesMap，按 rr:logicalTable 识别
            model.listSubjectsWithProperty(R2rmlVocabulary.LOGICAL_TABLE).forEachRemaining(subject -> {
                maps.add(readMap(model, subject));
            });
        }
        if (maps.isEmpty()) {
            throw new IllegalArgumentException("R2RML 中没有 TriplesMap");
        }
        return new R2rmlMapping(maps);
    }

    private static R2rmlMapping.TriplesMap readMap(Model model, Resource map) {
        Resource logical = map.getPropertyResourceValue(R2rmlVocabulary.LOGICAL_TABLE);
        String tableName = logical == null ? null : string(logical, R2rmlVocabulary.TABLE_NAME);
        String sqlQuery = logical == null ? null : string(logical, R2rmlVocabulary.SQL_QUERY);
        Resource subjectMap = map.getPropertyResourceValue(R2rmlVocabulary.SUBJECT_MAP);
        LinkedHashSet<String> classIris = new LinkedHashSet<>();
        if (subjectMap != null) {
            for (Statement classStmt : subjectMap.listProperties(R2rmlVocabulary.CLASS).toList()) {
                if (classStmt.getObject().isURIResource()) {
                    classIris.add(classStmt.getResource().getURI());
                }
            }
        }
        List<R2rmlMapping.PredicateObject> properties = new ArrayList<>();
        for (Statement pomStmt : map.listProperties(R2rmlVocabulary.PREDICATE_OBJECT_MAP).toList()) {
            Resource pom = pomStmt.getResource();
            String predicate = constantIri(pom, R2rmlVocabulary.PREDICATE, R2rmlVocabulary.PREDICATE_MAP);
            if (predicate == null) {
                continue;
            }
            Resource objectMap = pom.getPropertyResourceValue(R2rmlVocabulary.OBJECT_MAP);
            RDFNode constantObject = constantObject(pom, objectMap);
            if (RDF.type.getURI().equals(predicate)) {
                if (constantObject != null && constantObject.isURIResource()) {
                    classIris.add(constantObject.asResource().getURI());
                }
                continue;
            }
            boolean iriObject = false;
            String datatype = null;
            String column = null;
            String parentMapId = null;
            List<R2rmlMapping.Join> joins = new ArrayList<>();
            if (objectMap != null) {
                Resource termType = objectMap.getPropertyResourceValue(R2rmlVocabulary.TERM_TYPE);
                iriObject = termType != null && R2rmlVocabulary.IRI.equals(termType)
                        || objectMap.hasProperty(R2rmlVocabulary.PARENT_TRIPLES_MAP);
                Resource dt = objectMap.getPropertyResourceValue(R2rmlVocabulary.DATATYPE);
                datatype = dt == null ? null : dt.getURI();
                column = string(objectMap, R2rmlVocabulary.COLUMN);
                Resource parent = objectMap.getPropertyResourceValue(R2rmlVocabulary.PARENT_TRIPLES_MAP);
                parentMapId = parent == null ? null : idOf(parent);
                for (Statement joinStmt : objectMap.listProperties(R2rmlVocabulary.JOIN_CONDITION).toList()) {
                    Resource join = joinStmt.getResource();
                    joins.add(new R2rmlMapping.Join(
                            string(join, R2rmlVocabulary.CHILD), string(join, R2rmlVocabulary.PARENT)));
                }
            } else if (constantObject != null && constantObject.isURIResource()) {
                iriObject = true;
            }
            properties.add(new R2rmlMapping.PredicateObject(
                    predicate, iriObject, datatype, column, parentMapId, joins));
        }
        List<String> classes = new ArrayList<>(classIris);
        String classIri = classes.isEmpty() ? null : classes.get(0);
        return new R2rmlMapping.TriplesMap(idOf(map), tableName, sqlQuery, classIri, classes, properties);
    }

    private static RDFNode constantObject(Resource pom, Resource objectMap) {
        if (pom.getProperty(R2rmlVocabulary.OBJECT) != null) {
            return pom.getProperty(R2rmlVocabulary.OBJECT).getObject();
        }
        if (objectMap != null && objectMap.getProperty(R2rmlVocabulary.CONSTANT) != null) {
            return objectMap.getProperty(R2rmlVocabulary.CONSTANT).getObject();
        }
        return null;
    }

    private static String constantIri(Resource pom, org.apache.jena.rdf.model.Property shortcut,
            org.apache.jena.rdf.model.Property mapProperty) {
        Resource shortcutValue = pom.getPropertyResourceValue(shortcut);
        if (shortcutValue != null && shortcutValue.isURIResource()) {
            return shortcutValue.getURI();
        }
        Resource predicateMap = pom.getPropertyResourceValue(mapProperty);
        if (predicateMap == null) {
            return null;
        }
        RDFNode constant = predicateMap.getProperty(R2rmlVocabulary.CONSTANT) == null
                ? null
                : predicateMap.getProperty(R2rmlVocabulary.CONSTANT).getObject();
        return constant != null && constant.isURIResource() ? constant.asResource().getURI() : null;
    }

    private static String string(Resource resource, org.apache.jena.rdf.model.Property property) {
        Statement statement = resource.getProperty(property);
        if (statement == null) {
            return null;
        }
        RDFNode object = statement.getObject();
        return object.isLiteral() ? object.asLiteral().getLexicalForm() : object.toString();
    }

    private static String idOf(Resource resource) {
        return resource.isURIResource() ? resource.getURI() : resource.getId().getLabelString();
    }
}
