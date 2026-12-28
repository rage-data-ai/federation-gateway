package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import static com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary.JOIN_FROM;
import static com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary.JOIN_TO;
import static com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary.MAPPED_COLUMN;
import static com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary.MAPPED_TABLE;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.OWL2;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;

import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;

/**
 * 按 Stardog {@code VirtualGraphDataModelGenerator} 从 R2RML 推 OWL TBox，并投影 {@code fed:} 注解。
 * 不写 ABox。上传的 R2RML 按其自身 IRI 推 TBox，不改写。
 */
public final class R2rmlTboxWriter {

    public enum OnConflict {
        SKIP,
        OVERWRITE,
        FAIL;

        public static OnConflict parse(String value, String fallback) {
            String raw = value == null || value.isBlank() ? fallback : value;
            if (raw == null || raw.isBlank()) {
                return SKIP;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "overwrite" -> OVERWRITE;
                case "fail" -> FAIL;
                default -> SKIP;
            };
        }
    }

    public record Plan(List<R2rmlDiff.Item> diff, boolean failed, String failReason) {
    }

    private R2rmlTboxWriter() {
    }

    public static Plan apply(
            Model model,
            Snapshot existing,
            R2rmlMapping mapping,
            String catalog,
            String schema,
            OnConflict onConflict,
            String baseIri,
            Set<String> referenceTables) {
        List<R2rmlDiff.Item> diff = new ArrayList<>();
        Map<String, Concept> classByTable = new LinkedHashMap<>();
        for (Concept concept : existing.concepts()) {
            if (concept.table() != null && !concept.table().isBlank()) {
                classByTable.put(concept.table().trim().toLowerCase(Locale.ROOT), concept);
            }
        }
        Map<String, String> classIriByMap = new LinkedHashMap<>();
        Map<String, String> tableByMap = new LinkedHashMap<>();
        List<ResolvedMap> resolved = new ArrayList<>();
        for (R2rmlMapping.TriplesMap map : mapping.maps()) {
            if (map.classIris() == null || map.classIris().isEmpty()) {
                diff.add(R2rmlDiff.Item.skipped(map.tableName(), "没有常量 rdf:type / rr:class，不产生 owl:Class"));
                continue;
            }
            String table = null;
            if (map.sqlQuery() != null && !map.sqlQuery().isBlank()) {
                diff.add(R2rmlDiff.Item.note(map.id(), "无物理表"));
            } else {
                QualifiedTable qualified = QualifiedTable.parse(map.tableName(), catalog, schema);
                if (qualified == null) {
                    diff.add(R2rmlDiff.Item.skipped(
                            map.tableName(), "rr:tableName 无法补齐为 catalog.schema.table"));
                    continue;
                }
                table = qualified.qualified();
            }
            classIriByMap.put(map.id(), map.classIri());
            tableByMap.put(map.id(), table);
            resolved.add(new ResolvedMap(map, table));
        }

        List<ResolvedMap> accepted = new ArrayList<>();
        for (ResolvedMap item : resolved) {
            Concept sameTable = item.table == null ? null : classByTable.get(item.table.toLowerCase(Locale.ROOT));
            if (isReference(item.table, referenceTables)) {
                if (sameTable == null) {
                    return new Plan(diff, true, "关联参照表已不再映射: " + item.table);
                }
                accepted.add(item);
                continue;
            }
            boolean iriExists = item.map.classIris().stream()
                    .anyMatch(iri -> existing.concepts().stream().anyMatch(c -> iri.equals(c.iri())));
            boolean tableConflict = sameTable != null && item.map.classIris().stream().noneMatch(sameTable.iri()::equals);
            if (tableConflict || iriExists) {
                if (onConflict == OnConflict.FAIL) {
                    return new Plan(diff, true, "冲突: 表 " + item.table + " 或 IRI " + item.map.classIri() + " 已存在");
                }
                if (onConflict == OnConflict.SKIP) {
                    diff.add(R2rmlDiff.Item.skipped(
                            item.table,
                            tableConflict
                                    ? "同一张表已有 IRI 不同的类: " + sameTable.iri()
                                    : "同一完整 IRI 已存在: " + item.map.classIri()));
                    accepted.add(item);
                    continue;
                }
            }
            accepted.add(item);
        }

        Map<String, String> effectiveClass = new LinkedHashMap<>();
        for (ResolvedMap item : accepted) {
            Concept sameTable = item.table == null ? null : classByTable.get(item.table.toLowerCase(Locale.ROOT));
            String classIri = item.map.classIri();
            if (sameTable != null && (isReference(item.table, referenceTables)
                    || onConflict == OnConflict.OVERWRITE || onConflict == OnConflict.SKIP)) {
                classIri = sameTable.iri();
            } else if (onConflict == OnConflict.SKIP) {
                Concept sameIri = existing.concepts().stream()
                        .filter(concept -> item.map.classIri().equals(concept.iri()))
                        .findFirst()
                        .orElse(null);
                if (sameIri != null) {
                    classIri = sameIri.iri();
                }
            }
            effectiveClass.put(item.map.id(), classIri);
        }

        for (ResolvedMap item : accepted) {
            String classIri = effectiveClass.get(item.map.id());
            if (isReference(item.table, referenceTables)) {
                // 保留旧表的类与字段，只允许补齐旧表指向本次所选表的关系。
                for (R2rmlMapping.PredicateObject property : item.map.properties()) {
                    String target = property.parentMapId() == null ? null : tableByMap.get(property.parentMapId());
                    if (property.iriObject() && target != null && !isReference(target, referenceTables)) {
                        writeObjectProperty(
                                model, existing, item, property, classIri, effectiveClass, tableByMap, OnConflict.SKIP, baseIri, diff);
                    }
                }
                continue;
            }
            Concept sameTable = item.table == null ? null : classByTable.get(item.table.toLowerCase(Locale.ROOT));
            boolean overwriteManual = onConflict == OnConflict.OVERWRITE && sameTable != null
                    && item.map.classIris().stream().noneMatch(sameTable.iri()::equals);
            boolean skipExisting = onConflict == OnConflict.SKIP && (sameTable != null
                    || existing.concepts().stream().anyMatch(concept -> classIri.equals(concept.iri())));
            if (!skipExisting) {
                writeClass(model, classIri, item, overwriteManual ? sameTable : null);
                if (overwriteManual) {
                    diff.add(R2rmlDiff.Item.overwritten(item.table, classIri));
                } else {
                    diff.add(R2rmlDiff.Item.added(item.table, classIri));
                }
            }
            for (String extraClass : item.map.classIris()) {
                if (extraClass.equals(item.map.classIri()) || extraClass.equals(classIri)) {
                    continue;
                }
                writeClass(model, extraClass, item, null);
                diff.add(R2rmlDiff.Item.added(item.table, extraClass));
            }
            for (R2rmlMapping.PredicateObject property : item.map.properties()) {
                if (property.iriObject()) {
                    writeObjectProperty(
                            model, existing, item, property, classIri, effectiveClass, tableByMap, onConflict, baseIri, diff);
                } else {
                    writeDatatypeProperty(model, existing, item, property, classIri, onConflict, baseIri, diff);
                }
            }
        }
        return new Plan(diff, false, null);
    }

    private static boolean isReference(String table, Set<String> referenceTables) {
        return table != null && referenceTables.contains(table.toLowerCase(Locale.ROOT));
    }

    private static void writeClass(Model model, String classIri, ResolvedMap item, Concept manual) {
        Resource clazz = model.getResource(classIri);
        if (manual == null) {
            clazz.removeAll(RDF.type);
            clazz.removeAll(RDFS.label);
            clazz.removeAll(MAPPED_TABLE);
        }
        clazz.addProperty(RDF.type, OWL2.Class);
        if (!clazz.hasProperty(RDFS.label)) {
            String label = item.table == null ? OntologyVocabulary.displayName(classIri) : tableLocal(item.table);
            clazz.addProperty(RDFS.label, label);
        }
        if (item.table != null) {
            clazz.removeAll(MAPPED_TABLE);
            clazz.addProperty(MAPPED_TABLE, item.table);
        }
    }

    private static void writeDatatypeProperty(
            Model model,
            Snapshot existing,
            ResolvedMap item,
            R2rmlMapping.PredicateObject property,
            String classIri,
            OnConflict onConflict,
            String baseIri,
            List<R2rmlDiff.Item> diff) {
        String propertyIri = property.predicateIri();
        Attribute reused = null;
        if (onConflict == OnConflict.OVERWRITE && property.column() != null) {
            reused = existing.attributes().stream()
                    .filter(attribute -> classIri.equals(attribute.domain())
                            && property.column().equals(attribute.column()))
                    .findFirst()
                    .orElse(null);
        }
        if (reused != null) {
            propertyIri = reused.iri();
        } else if (onConflict == OnConflict.OVERWRITE && !classIri.equals(item.map.classIri()) && item.table != null) {
            String[] parts = item.table.split("\\.", 3);
            if (parts.length == 3 && property.column() != null) {
                propertyIri = R2rmlIri.datatypePropertyIri(baseIri, parts[0], parts[1], parts[2], property.column());
            }
        }
        String skipPropertyIri = propertyIri;
        if (onConflict == OnConflict.SKIP && existing.attributes().stream()
                .anyMatch(attribute -> skipPropertyIri.equals(attribute.iri())
                        || (classIri.equals(attribute.domain()) && property.column() != null
                                && property.column().equals(attribute.column())))) {
            return;
        }
        Resource resource = model.getResource(propertyIri);
        resource.addProperty(RDF.type, OWL2.DatatypeProperty);
        resource.removeAll(RDFS.domain);
        resource.addProperty(RDFS.domain, model.getResource(classIri));
        if (property.datatypeIri() != null) {
            resource.removeAll(RDFS.range);
            resource.addProperty(RDFS.range, model.getResource(property.datatypeIri()));
        }
        if (!resource.hasProperty(RDFS.label)) {
            resource.addProperty(RDFS.label, property.column() == null
                    ? OntologyVocabulary.displayName(propertyIri)
                    : property.column());
        }
        if (property.column() != null) {
            resource.removeAll(MAPPED_COLUMN);
            resource.addProperty(MAPPED_COLUMN, property.column());
        }
        diff.add(R2rmlDiff.Item.added(item.table, propertyIri));
    }

    private static void writeObjectProperty(
            Model model,
            Snapshot existing,
            ResolvedMap item,
            R2rmlMapping.PredicateObject property,
            String classIri,
            Map<String, String> effectiveClass,
            Map<String, String> tableByMap,
            OnConflict onConflict,
            String baseIri,
            List<R2rmlDiff.Item> diff) {
        String rangeIri = property.parentMapId() == null ? null : effectiveClass.get(property.parentMapId());
        if (rangeIri == null && property.parentMapId() != null) {
            String parentTable = tableByMap.get(property.parentMapId());
            if (parentTable != null) {
                rangeIri = existing.concepts().stream()
                        .filter(concept -> parentTable.equalsIgnoreCase(concept.table()))
                        .map(Concept::iri)
                        .findFirst()
                        .orElse(null);
            }
        }
        String joinFrom = property.joins().isEmpty() ? property.column() : property.joins().get(0).child();
        String joinTo = property.joins().isEmpty() ? null : property.joins().get(0).parent();
        String propertyIri = property.predicateIri();
        if (onConflict == OnConflict.OVERWRITE && joinFrom != null && joinTo != null) {
            Relation reused = existing.relations().stream()
                    .filter(relation -> classIri.equals(relation.domain())
                            && joinFrom.equals(relation.joinFrom())
                            && joinTo.equals(relation.joinTo()))
                    .findFirst()
                    .orElse(null);
            if (reused != null) {
                propertyIri = reused.iri();
            } else if (!classIri.equals(item.map.classIri()) && item.table != null) {
                String[] parts = item.table.split("\\.", 3);
                if (parts.length == 3) {
                    List<String> cols = property.joins().stream().map(R2rmlMapping.Join::child).toList();
                    propertyIri = R2rmlIri.objectPropertyIri(baseIri, parts[0], parts[1], parts[2], cols);
                }
            }
        }
        String skipPropertyIri = propertyIri;
        if (onConflict == OnConflict.SKIP && existing.relations().stream()
                .anyMatch(relation -> skipPropertyIri.equals(relation.iri())
                        || (classIri.equals(relation.domain()) && joinFrom != null && joinFrom.equals(relation.joinFrom())
                                && joinTo != null && joinTo.equals(relation.joinTo())))) {
            return;
        }
        Resource resource = model.getResource(propertyIri);
        resource.addProperty(RDF.type, OWL2.ObjectProperty);
        resource.removeAll(RDFS.domain);
        resource.addProperty(RDFS.domain, model.getResource(classIri));
        if (rangeIri != null) {
            resource.removeAll(RDFS.range);
            resource.addProperty(RDFS.range, model.getResource(rangeIri));
        }
        if (!resource.hasProperty(RDFS.label)) {
            resource.addProperty(RDFS.label, joinFrom == null ? OntologyVocabulary.displayName(propertyIri) : joinFrom);
        }
        if (joinFrom != null) {
            resource.removeAll(JOIN_FROM);
            resource.addProperty(JOIN_FROM, joinFrom);
        }
        if (joinTo != null) {
            resource.removeAll(JOIN_TO);
            resource.addProperty(JOIN_TO, joinTo);
        }
        diff.add(R2rmlDiff.Item.added(item.table, propertyIri));
    }

    private static String tableLocal(String table) {
        int dot = table.lastIndexOf('.');
        return dot < 0 ? table : table.substring(dot + 1);
    }

    private record ResolvedMap(R2rmlMapping.TriplesMap map, String table) {
    }
}
