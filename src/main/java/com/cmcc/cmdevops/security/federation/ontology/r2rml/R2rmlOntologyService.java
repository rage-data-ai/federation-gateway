package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVocabulary;
import com.cmcc.cmdevops.security.federation.ontology.r2rml.R2rmlTboxWriter.OnConflict;

/**
 * 从直接映射或上传的 R2RML 推 OWL TBox，投影 {@code fed:} 注解，并同步写入 Milvus。
 * 写入成功后把 R2RML 原文存成文件。
 */
@Service
public class R2rmlOntologyService {

    private final MetadataStore metadata;
    private final OntologyRepository repository;
    private final OntologyStore store;
    private final OntologyTermIndex terms;
    private final FederationProperties properties;
    private final R2rmlFileStore files;
    private final MetadataKeyEnricher keys;
    private final AxiomGenerator axioms;
    private final CodeListGenerator codes;

    public R2rmlOntologyService(
            MetadataStore metadata,
            OntologyRepository repository,
            OntologyStore store,
            OntologyTermIndex terms,
            FederationProperties properties,
            R2rmlFileStore files,
            MetadataKeyEnricher keys,
            AxiomGenerator axioms,
            CodeListGenerator codes) {
        this.metadata = metadata;
        this.repository = repository;
        this.store = store;
        this.terms = terms;
        this.properties = properties;
        this.files = files;
        this.keys = keys;
        this.axioms = axioms;
        this.codes = codes;
    }

    public record GenerateRequest(
            String catalog, String schema, List<String> tables, String onConflict, Boolean dryRun, String subject) {
    }

    public record ImportRequest(String r2rml, String catalog, String schema, String onConflict) {
    }

    public record Result(String r2rml, R2rmlDiff diff, boolean dryRun, String savedFile) {
        public Result(String r2rml, R2rmlDiff diff, boolean dryRun) {
            this(r2rml, diff, dryRun, null);
        }
    }

    public Result generate(GenerateRequest request) {
        if (request == null || blank(request.catalog()) || blank(request.schema())) {
            throw new IllegalArgumentException("请指定 catalog 和 schema");
        }
        List<TableSnapshot> selected = selectTables(request);
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("没有匹配的已采集元数据表");
        }
        if (!Boolean.TRUE.equals(request.dryRun()) && blank(request.subject())) {
            throw new IllegalArgumentException("请指定主题域");
        }
        if (!blank(request.subject())) {
            requireTablesInSubject(selected, request.subject().trim());
        }
        List<TableSnapshot> mapping = keys.copyAndEnrich(withMappedTables(
                selected,
                metadata.list(),
                repository.snapshot().concepts(),
                request.catalog(),
                request.schema(),
                request.subject()));
        List<TableSnapshot> selectedMapped = selectedCopies(mapping, selected);
        Set<String> referenceTables = new LinkedHashSet<>();
        mapping.forEach(table -> referenceTables.add(table.key().toLowerCase(Locale.ROOT)));
        selectedMapped.forEach(table -> referenceTables.remove(table.key().toLowerCase(Locale.ROOT)));
        List<R2rmlDiff.Item> inferred = LogicalForeignKeyInferrer.infer(mapping);
        DirectMappingGenerator.Generated generated =
                DirectMappingGenerator.generate(properties.getR2rml().baseIri(), mapping);
        if (Boolean.TRUE.equals(request.dryRun())) {
            List<R2rmlDiff.Item> notes = new ArrayList<>(inferred);
            notes.addAll(generated.notes());
            notes.addAll(axioms.preview(selectedMapped));
            return new Result(generated.r2rml(), new R2rmlDiff(notes), true);
        }
        repository.beginBulk();
        try {
            Result applied = apply(generated.r2rml(), request.catalog(), request.schema(), request.onConflict(), referenceTables);
            List<R2rmlDiff.Item> items = new ArrayList<>(inferred);
            items.addAll(generated.notes());
            items.addAll(applied.diff().items());
            items.addAll(markIdentifiers(selectedMapped));
            items.addAll(assignSubject(selectedMapped, request.subject()));
            items.addAll(applySourceComments(selectedMapped));
            items.addAll(codes.write(selectedMapped, request.onConflict()));
            items.addAll(axioms.write(selectedMapped, request.onConflict()));
            return new Result(generated.r2rml(), new R2rmlDiff(items), false, applied.savedFile());
        } finally {
            repository.endBulk();
            terms.rebuildAsync(repository.snapshot());
        }
    }

    public Result importMapping(ImportRequest request) {
        if (request == null || blank(request.r2rml())) {
            throw new IllegalArgumentException("请上传或粘贴 R2RML");
        }
        Result applied = apply(request.r2rml(), request.catalog(), request.schema(), request.onConflict(), Set.of());
        terms.rebuildAsync(repository.snapshot());
        return applied;
    }

    public void rebuildMilvus() {
        terms.rebuildAsync(repository.snapshot());
    }

    private Result apply(String r2rml, String catalog, String schema, String onConflict, Set<String> referenceTables) {
        terms.requireReady();
        R2rmlMapping mapping = R2rmlParser.parse(r2rml);
        OnConflict strategy = OnConflict.parse(onConflict, properties.getR2rml().onConflict());
        String before = repository.turtle();
        var existing = repository.snapshot();
        try {
            R2rmlTboxWriter.Plan[] plan = new R2rmlTboxWriter.Plan[1];
            store.write(model -> {
                plan[0] = R2rmlTboxWriter.apply(
                        model,
                        existing,
                        mapping,
                        catalog,
                        schema,
                        strategy,
                        properties.getR2rml().baseIri(),
                        referenceTables);
                if (plan[0].failed()) {
                    throw new IllegalStateException(plan[0].failReason());
                }
            });
            R2rmlFileStore.SavedMapping saved = files.save(catalog, schema, r2rml);
            return new Result(r2rml, new R2rmlDiff(plan[0].diff()), false, saved.fileName());
        } catch (RuntimeException e) {
            repository.restoreTurtle(before);
            throw e;
        }
    }

    /**
     * 增量导入时把同主题域里已经映射过的表一并纳入推断和 R2RML，
     * 这样新表才能和原先导入的表生成 Join。
     */
    static List<TableSnapshot> withMappedTables(
            List<TableSnapshot> selected,
            List<TableSnapshot> metadata,
            List<Concept> concepts,
            String catalog,
            String schema,
            String subject) {
        List<TableSnapshot> mapping = new ArrayList<>(selected);
        Set<String> seen = new LinkedHashSet<>();
        for (TableSnapshot table : selected) {
            seen.add(table.key().toLowerCase(Locale.ROOT));
        }
        String wantedSubject = blank(subject) ? "" : subject.trim();
        Set<String> mapped = new LinkedHashSet<>();
        for (Concept concept : concepts == null ? List.<Concept>of() : concepts) {
            if (concept.table() == null || concept.table().isBlank()) {
                continue;
            }
            String owner = concept.subject() == null || concept.subject().isBlank() ? "" : concept.subject().trim();
            if (!owner.equals(wantedSubject)) {
                continue;
            }
            mapped.add(concept.table().trim().toLowerCase(Locale.ROOT));
        }
        for (TableSnapshot table : metadata == null ? List.<TableSnapshot>of() : metadata) {
            if (!catalog.equalsIgnoreCase(table.getCatalog()) || !schema.equalsIgnoreCase(table.getSchema())) {
                continue;
            }
            String key = table.key().toLowerCase(Locale.ROOT);
            if (seen.contains(key) || !mapped.contains(key)) {
                continue;
            }
            mapping.add(table);
            seen.add(key);
        }
        return mapping;
    }

    private static List<TableSnapshot> selectedCopies(List<TableSnapshot> mapping, List<TableSnapshot> selected) {
        Set<String> keys = new LinkedHashSet<>();
        for (TableSnapshot table : selected) {
            keys.add(table.key().toLowerCase(Locale.ROOT));
        }
        List<TableSnapshot> copies = new ArrayList<>();
        for (TableSnapshot table : mapping) {
            if (keys.contains(table.key().toLowerCase(Locale.ROOT))) {
                copies.add(table);
            }
        }
        return copies;
    }

    private List<TableSnapshot> selectTables(GenerateRequest request) {
        Set<String> wanted = new LinkedHashSet<>();
        if (request.tables() != null) {
            request.tables().forEach(table -> wanted.add(table.toLowerCase(Locale.ROOT)));
        }
        List<TableSnapshot> selected = new ArrayList<>();
        for (TableSnapshot table : metadata.list()) {
            if (!request.catalog().equalsIgnoreCase(table.getCatalog())
                    || !request.schema().equalsIgnoreCase(table.getSchema())) {
                continue;
            }
            if (!wanted.isEmpty() && !wanted.contains(table.getTable().toLowerCase(Locale.ROOT))
                    && !wanted.contains(table.key().toLowerCase(Locale.ROOT))) {
                continue;
            }
            selected.add(table);
        }
        return selected;
    }

    private List<R2rmlDiff.Item> markIdentifiers(List<TableSnapshot> tables) {
        List<R2rmlDiff.Item> diff = new ArrayList<>();
        var snapshot = repository.snapshot();
        for (TableSnapshot table : tables) {
            if (table.getPrimaryKey() == null) {
                continue;
            }
            Concept concept = snapshot.concepts().stream()
                    .filter(item -> item.table() != null && item.table().equalsIgnoreCase(table.key()))
                    .findFirst()
                    .orElse(null);
            if (concept == null) {
                continue;
            }
            for (Attribute attribute : snapshot.attributes()) {
                if (!concept.iri().equals(attribute.domain()) || attribute.column() == null || attribute.identifier()) {
                    continue;
                }
                boolean pk = table.getPrimaryKey().stream().anyMatch(attribute.column()::equalsIgnoreCase);
                if (!pk) {
                    continue;
                }
                try {
                    repository.saveAttributeByIri(new Attribute(
                            attribute.name(), attribute.labelZh(), attribute.labelEn(), attribute.aliases(),
                            attribute.comment(), attribute.domain(),
                            attribute.datatype() == null || attribute.datatype().isBlank() ? "string" : attribute.datatype(),
                            attribute.column(), attribute.unit(), true, null, attribute.iri()));
                    diff.add(R2rmlDiff.Item.note(table.key(), "主键属性 " + attribute.column()));
                } catch (RuntimeException e) {
                    diff.add(R2rmlDiff.Item.skipped(table.key(), "主键标记失败: " + e.getMessage()));
                }
            }
        }
        return diff;
    }

    private void requireTablesInSubject(List<TableSnapshot> tables, String subject) {
        for (TableSnapshot table : tables) {
            for (Concept concept : repository.snapshot().concepts()) {
                if (concept.table() == null || !concept.table().equalsIgnoreCase(table.key())) {
                    continue;
                }
                String owner = concept.subject() == null || concept.subject().isBlank() ? null : concept.subject().trim();
                if (owner != null && !owner.equals(subject)) {
                    throw new IllegalArgumentException("表 " + table.key() + " 已经是主题域 " + owner
                            + " 里的概念，一张表只能属于一个主题域；要换主题域请先删除这个概念");
                }
            }
        }
    }

    private List<R2rmlDiff.Item> applySourceComments(List<TableSnapshot> tables) {
        List<R2rmlDiff.Item> diff = new ArrayList<>();
        var snapshot = repository.snapshot();
        for (TableSnapshot table : tables) {
            Concept concept = snapshot.concepts().stream()
                    .filter(item -> item.table() != null && item.table().equalsIgnoreCase(table.key()))
                    .findFirst()
                    .orElse(null);
            if (concept == null) {
                continue;
            }
            String tableLocal = table.getTable();
            String label = concept.labelZh();
            boolean placeholder = label == null || label.isBlank() || label.equals(concept.name())
                    || label.equalsIgnoreCase(tableLocal) || label.equalsIgnoreCase(table.key());
            String nextLabel = placeholder && table.getComment() != null && !table.getComment().isBlank()
                    ? clip(table.getComment(), 40)
                    : label;
            String nextComment = concept.comment() == null || concept.comment().isBlank()
                    ? table.getComment()
                    : concept.comment();
            String timeColumn = concept.timeColumn();
            if (timeColumn == null || timeColumn.isBlank()) {
                timeColumn = inferTimeColumn(table);
            }
            boolean largeTable = concept.largeTable() || largeTable(table);
            if (!java.util.Objects.equals(nextLabel, concept.labelZh())
                    || !java.util.Objects.equals(nextComment, concept.comment())
                    || !java.util.Objects.equals(timeColumn, concept.timeColumn())
                    || largeTable != concept.largeTable()) {
                try {
                    repository.saveConceptByIri(new Concept(
                            concept.name(), nextLabel, concept.labelEn(), concept.aliases(), nextComment,
                            concept.parent(), concept.table(), timeColumn, largeTable, concept.subject(),
                            concept.certified(), concept.iri()));
                    diff.add(R2rmlDiff.Item.note(table.key(), "已补中文名和时间列"));
                } catch (RuntimeException e) {
                    diff.add(R2rmlDiff.Item.skipped(table.key(), "中文名未写入: " + e.getMessage()));
                }
            }
            snapshot = repository.snapshot();
            concept = snapshot.concepts().stream()
                    .filter(item -> item.table() != null && item.table().equalsIgnoreCase(table.key()))
                    .findFirst()
                    .orElse(concept);
            String conceptIri = concept.iri();
            if (table.getColumns() == null) {
                continue;
            }
            for (var column : table.getColumns()) {
                if (column.getName() == null || column.getComment() == null || column.getComment().isBlank()) {
                    continue;
                }
                Attribute attribute = snapshot.attributes().stream()
                        .filter(item -> conceptIri.equals(item.domain())
                                && column.getName().equalsIgnoreCase(item.column()))
                        .findFirst()
                        .orElse(null);
                if (attribute == null) {
                    continue;
                }
                String attrLabel = attribute.labelZh();
                boolean attrPlaceholder = attrLabel == null || attrLabel.isBlank()
                        || attrLabel.equals(attribute.name())
                        || attrLabel.equalsIgnoreCase(column.getName());
                if (!attrPlaceholder && attribute.comment() != null && !attribute.comment().isBlank()) {
                    continue;
                }
                try {
                    repository.saveAttributeByIri(new Attribute(
                            attribute.name(),
                            attrPlaceholder ? clip(column.getComment(), 40) : attribute.labelZh(),
                            attribute.labelEn(),
                            attribute.aliases(),
                            attribute.comment() == null || attribute.comment().isBlank()
                                    ? column.getComment()
                                    : attribute.comment(),
                            attribute.domain(),
                            attribute.datatype() == null || attribute.datatype().isBlank() ? "string" : attribute.datatype(),
                            attribute.column(),
                            attribute.unit(),
                            attribute.identifier(),
                            attribute.codeList(),
                            attribute.iri()));
                } catch (RuntimeException e) {
                    diff.add(R2rmlDiff.Item.skipped(table.key(), column.getName() + " 中文名未写入: " + e.getMessage()));
                }
            }
        }
        return diff;
    }

    private static String inferTimeColumn(TableSnapshot table) {
        if (table.getColumns() == null) {
            return null;
        }
        String fallback = null;
        for (var column : table.getColumns()) {
            if (column.getName() == null) {
                continue;
            }
            String name = column.getName().toLowerCase(Locale.ROOT).replace("_", "");
            if (name.equals("createtime") || name.equals("createdat") || name.equals("eventtime")
                    || name.equals("logtime") || name.equals("occurtime")) {
                return column.getName();
            }
            if (fallback == null && (name.endsWith("time") || name.endsWith("date"))) {
                fallback = column.getName();
            }
        }
        return fallback;
    }

    private static boolean largeTable(TableSnapshot table) {
        String name = table.getTable() == null ? "" : table.getTable().toLowerCase(Locale.ROOT);
        return name.contains("log") || name.contains("backup") || name.contains("history")
                || name.contains("record") || name.contains("detail");
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private List<R2rmlDiff.Item> assignSubject(List<TableSnapshot> tables, String subject) {
        if (blank(subject)) {
            return List.of();
        }
        String wanted = subject.trim();
        Set<String> selected = new LinkedHashSet<>();
        tables.forEach(table -> selected.add(table.key().toLowerCase(Locale.ROOT)));
        List<Concept> concepts = repository.snapshot().concepts();
        store.write(model -> {
            for (Concept concept : concepts) {
                if (concept.table() == null || !selected.contains(concept.table().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                var resource = model.getResource(concept.iri());
                if (!resource.hasProperty(OntologyVocabulary.SUBJECT)) {
                    resource.addProperty(OntologyVocabulary.SUBJECT, wanted);
                }
            }
        });
        return List.of(R2rmlDiff.Item.note(wanted, "生成的类归入主题域 " + wanted));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
