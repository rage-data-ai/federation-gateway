package com.cmcc.cmdevops.security.federation.ontology;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.DefinedConcept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;

/**
 * 本体健康检查：对齐商业本体平台 / Auto Ontology 的 Validate 阶段，
 * 在问数前暴露映射缺口、未审定口径、孤儿实体等可操作问题。
 */
@Service
public class OntologyHealthService {

    public static final String ERROR = "error";
    public static final String WARN = "warn";
    public static final String INFO = "info";

    private final OntologyRepository repository;
    private final MetadataStore metadata;

    public OntologyHealthService(OntologyRepository repository, MetadataStore metadata) {
        this.repository = repository;
        this.metadata = metadata;
    }

    public HealthReport assess() {
        return assess(repository.snapshot(), metadata.list());
    }

    HealthReport assess(Snapshot snapshot, List<TableSnapshot> tables) {
        List<Issue> issues = new ArrayList<>();
        Set<String> conceptNames = snapshot.concepts().stream().map(Concept::name).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> conceptIris = snapshot.concepts().stream().map(Concept::iri).collect(Collectors.toCollection(LinkedHashSet::new));
        java.util.function.Predicate<String> knownConcept = key -> key != null && (conceptNames.contains(key) || conceptIris.contains(key)
                || conceptIris.contains(OntologyVocabulary.resolveIri(key)));
        Map<String, TableSnapshot> tablesByKey = new LinkedHashMap<>();
        for (TableSnapshot table : tables) {
            if (table != null && table.key() != null) {
                tablesByKey.put(table.key().toLowerCase(Locale.ROOT), table);
            }
        }
        Set<String> mappedTables = new LinkedHashSet<>();

        for (Concept concept : snapshot.concepts()) {
            if (blank(concept.labelZh())) {
                issues.add(issue(WARN, "missing_label_zh", "concept", concept.name(),
                        "概念缺少中文标签", "补全 labelZh / aliases，否则术语召回弱"));
            }
            if (blank(concept.table())) {
                issues.add(issue(WARN, "concept_unmapped_table", "concept", concept.name(),
                        "概念未映射物理表", "填写 table=catalog.schema.table，问数才能落到 SQL"));
            } else {
                mappedTables.add(concept.table().strip().toLowerCase(Locale.ROOT));
                TableSnapshot meta = tablesByKey.get(concept.table().strip().toLowerCase(Locale.ROOT));
                if (meta == null) {
                    issues.add(issue(ERROR, "concept_table_missing_meta", "concept", concept.name(),
                            "映射表不在元数据中：" + concept.table(), "先在数据源页采集该表元数据，或修正映射"));
                }
                if (concept.largeTable() && blank(concept.timeColumn())) {
                    issues.add(issue(ERROR, "large_table_no_time", "concept", concept.name(),
                            "大表未配置时间列", "填写 timeColumn，否则问数会被时间过滤护栏拒绝"));
                } else if (meta != null && !blank(concept.timeColumn()) && !hasColumn(meta, concept.timeColumn())) {
                    issues.add(issue(ERROR, "time_column_missing", "concept", concept.name(),
                            "时间列不存在：" + concept.timeColumn(), "核对元数据列名或修正 timeColumn"));
                }
            }
            if (!blank(concept.parent()) && !knownConcept.test(concept.parent())) {
                issues.add(issue(ERROR, "broken_parent", "concept", concept.name(),
                        "父概念不存在：" + concept.parent(), "修复 parent 或补建父概念"));
            }
            if (!concept.certified()) {
                issues.add(issue(INFO, "uncertified_concept", "concept", concept.name(),
                        "概念尚未审定", "确认口径后勾选 certified，问数会优先采用"));
            }
            if (concept.aliases() == null || concept.aliases().isEmpty()) {
                issues.add(issue(INFO, "no_aliases", "concept", concept.name(),
                        "无中文别名", "增加 aliases 可提升口语提问命中率"));
            }
        }

        for (Attribute attribute : snapshot.attributes()) {
            if (blank(attribute.domain()) || !knownConcept.test(attribute.domain())) {
                issues.add(issue(ERROR, "orphan_attribute", "attribute", attribute.name(),
                        "属性所属概念缺失：" + nullToEmpty(attribute.domain()), "改 domain 或删除孤儿属性"));
                continue;
            }
            Concept owner = snapshot.concepts().stream()
                    .filter(c -> c.name().equals(attribute.domain()) || c.iri().equals(attribute.domain())
                            || c.iri().equals(OntologyVocabulary.resolveIri(attribute.domain())))
                    .findFirst().orElse(null);
            if (blank(attribute.column())) {
                issues.add(issue(WARN, "attribute_unmapped_column", "attribute", attribute.name(),
                        "属性未映射列", "填写 column，否则无法用于过滤/投影"));
            } else if (owner != null && !blank(owner.table())) {
                TableSnapshot meta = tablesByKey.get(owner.table().strip().toLowerCase(Locale.ROOT));
                if (meta != null && !hasColumn(meta, attribute.column())) {
                    issues.add(issue(ERROR, "attribute_column_missing", "attribute", attribute.name(),
                            "列不在元数据中：" + attribute.column(), "核对列名或重新采集元数据"));
                }
            }
            if (blank(attribute.labelZh())) {
                issues.add(issue(WARN, "missing_label_zh", "attribute", attribute.name(),
                        "属性缺少中文标签", "补全 labelZh"));
            }
        }

        for (Relation relation : snapshot.relations()) {
            if (blank(relation.domain()) || !knownConcept.test(relation.domain())
                    || blank(relation.range()) || !knownConcept.test(relation.range())) {
                issues.add(issue(ERROR, "broken_relation_ends", "relation", relation.name(),
                        "关系两端概念不完整", "补全 domain/range 到已有概念"));
            }
            if (blank(relation.joinFrom()) || blank(relation.joinTo())) {
                issues.add(issue(WARN, "relation_no_join", "relation", relation.name(),
                        "关系缺少 Join 列", "填写 joinFrom/joinTo，多表问数才能拼路径"));
            }
        }

        Set<String> ownedLists = snapshot.attributes().stream()
                .filter(a -> !blank(a.codeList()) && knownConcept.test(a.domain()))
                .map(Attribute::codeList)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (Code code : snapshot.codes()) {
            if (blank(code.codeList()) || !ownedLists.contains(code.codeList())) {
                issues.add(issue(WARN, "orphan_code", "code", code.name(),
                        "码值未挂到任何属性的 codeList", "在属性上设置 codeList，或删除孤儿码值"));
            }
        }

        for (DefinedConcept defined : snapshot.definedConcepts()) {
            if (blank(defined.base()) || !knownConcept.test(defined.base())) {
                issues.add(issue(ERROR, "broken_defined_base", "defined", defined.name(),
                        "派生概念基类缺失：" + nullToEmpty(defined.base()), "修复 base"));
            }
            if (!defined.certified()) {
                issues.add(issue(WARN, "uncertified_defined", "defined", defined.name(),
                        "派生口径尚未审定", "确认 SQL/条件后审定，避免问数误用草稿口径"));
            }
            if ((defined.conditions() == null || defined.conditions().isEmpty())
                    && blank(defined.sqlExpression())
                    && blank(defined.definitionText())) {
                issues.add(issue(WARN, "empty_defined", "defined", defined.name(),
                        "派生概念无条件/表达式/定义", "补全 conditions 或 sqlExpression"));
            }
        }

        List<String> unmapped = tablesByKey.keySet().stream()
                .filter(key -> !mappedTables.contains(key))
                .sorted()
                .limit(30)
                .toList();
        if (!unmapped.isEmpty()) {
            issues.add(issue(INFO, "catalog_tables_unmapped", "catalog", "*",
                    "元数据中有 " + (tablesByKey.size() - mappedTables.size()) + " 张表尚未映射到概念（示例最多 30）",
                    "按业务优先级勾选表起草，或忽略噪音表"));
        }

        issues.sort(Comparator
                .comparingInt((Issue i) -> severityRank(i.severity()))
                .thenComparing(Issue::code)
                .thenComparing(Issue::entity));

        int errors = (int) issues.stream().filter(i -> ERROR.equals(i.severity())).count();
        int warns = (int) issues.stream().filter(i -> WARN.equals(i.severity())).count();
        int infos = (int) issues.stream().filter(i -> INFO.equals(i.severity())).count();
        int score = Math.max(0, 100 - errors * 12 - warns * 4 - Math.min(20, infos));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("concepts", snapshot.concepts().size());
        summary.put("attributes", snapshot.attributes().size());
        summary.put("relations", snapshot.relations().size());
        summary.put("codes", snapshot.codes().size());
        summary.put("definedConcepts", snapshot.definedConcepts().size());
        summary.put("metadataTables", tablesByKey.size());
        summary.put("mappedTables", mappedTables.size());
        summary.put("errors", errors);
        summary.put("warnings", warns);
        summary.put("infos", infos);

        return new HealthReport(score, summary, issues, unmapped);
    }

    private static boolean hasColumn(TableSnapshot table, String column) {
        if (table.getColumns() == null || blank(column)) {
            return false;
        }
        String want = column.strip().toLowerCase(Locale.ROOT);
        for (ColumnSnapshot col : table.getColumns()) {
            if (col != null && col.getName() != null && want.equals(col.getName().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static int severityRank(String severity) {
        if (ERROR.equals(severity)) {
            return 0;
        }
        if (WARN.equals(severity)) {
            return 1;
        }
        return 2;
    }

    private static Issue issue(String severity, String code, String kind, String entity, String message, String hint) {
        return new Issue(severity, code, kind, entity, message, hint);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public record Issue(String severity, String code, String kind, String entity, String message, String hint) {
    }

    public record HealthReport(
            int score,
            Map<String, Object> summary,
            List<Issue> issues,
            List<String> unmappedTablesSample) {
    }
}
