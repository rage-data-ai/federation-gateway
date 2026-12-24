package com.cmcc.cmdevops.security.federation.ontology;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Axiom;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;

/**
 * 本体版本与当前快照的实体级 diff（商业平台常见「变更影响预览」的轻量版）。
 */
@Service
public class OntologyDiffService {

    private final OntologyRepository repository;
    private final OntologyVersionService versions;

    public OntologyDiffService(OntologyRepository repository, OntologyVersionService versions) {
        this.repository = repository;
        this.versions = versions;
    }

    /** 将指定版本与当前工作本体对比：base=版本，head=当前。 */
    public DiffReport diffVersionToCurrent(String versionId) {
        Snapshot base = versions.read(versionId);
        Snapshot head = repository.snapshot();
        return diff(base, head, versionId, "current");
    }

    DiffReport diff(Snapshot base, Snapshot head, String baseLabel, String headLabel) {
        List<Change> changes = new ArrayList<>();
        diffEntities(changes, "concept", index(base.concepts(), Concept::name), index(head.concepts(), Concept::name));
        diffEntities(changes, "attribute", index(base.attributes(), Attribute::name), index(head.attributes(), Attribute::name));
        diffEntities(changes, "relation", index(base.relations(), Relation::name), index(head.relations(), Relation::name));
        diffEntities(changes, "code", index(base.codes(), Code::name), index(head.codes(), Code::name));
        diffEntities(changes, "axiom", index(base.axioms(), Axiom::name),
                index(head.axioms(), Axiom::name));
        changes.sort(Comparator.comparing(Change::kind).thenComparing(Change::name).thenComparing(Change::op));

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("added", (int) changes.stream().filter(c -> "added".equals(c.op())).count());
        counts.put("removed", (int) changes.stream().filter(c -> "removed".equals(c.op())).count());
        counts.put("changed", (int) changes.stream().filter(c -> "changed".equals(c.op())).count());
        return new DiffReport(baseLabel, headLabel, counts, changes);
    }

    private static <T> Map<String, T> index(List<T> items, Function<T, String> nameOf) {
        Map<String, T> map = new LinkedHashMap<>();
        for (T item : items) {
            String name = nameOf.apply(item);
            if (name != null && !name.isBlank()) {
                map.put(name, item);
            }
        }
        return map;
    }

    private static <T> void diffEntities(
            List<Change> out, String kind, Map<String, T> base, Map<String, T> head) {
        Set<String> names = new LinkedHashSet<>();
        names.addAll(base.keySet());
        names.addAll(head.keySet());
        for (String name : names) {
            T left = base.get(name);
            T right = head.get(name);
            if (left == null) {
                out.add(new Change("added", kind, name, List.of("实体新增")));
            } else if (right == null) {
                out.add(new Change("removed", kind, name, List.of("实体删除")));
            } else if (!Objects.equals(String.valueOf(left), String.valueOf(right))) {
                out.add(new Change("changed", kind, name, fieldHints(left, right)));
            }
        }
    }

    private static List<String> fieldHints(Object left, Object right) {
        // record toString 已含字段；给出可读提示即可，避免反射依赖
        String a = String.valueOf(left);
        String b = String.valueOf(right);
        if (a.equals(b)) {
            return List.of();
        }
        List<String> hints = new ArrayList<>();
        if (left instanceof Concept lc && right instanceof Concept rc) {
            tip(hints, "labelZh", lc.labelZh(), rc.labelZh());
            tip(hints, "table", lc.table(), rc.table());
            tip(hints, "certified", String.valueOf(lc.certified()), String.valueOf(rc.certified()));
            tip(hints, "parent", lc.parent(), rc.parent());
        } else if (left instanceof Attribute la && right instanceof Attribute ra) {
            tip(hints, "column", la.column(), ra.column());
            tip(hints, "domain", la.domain(), ra.domain());
            tip(hints, "labelZh", la.labelZh(), ra.labelZh());
        } else if (left instanceof Relation lr && right instanceof Relation rr) {
            tip(hints, "domain", lr.domain(), rr.domain());
            tip(hints, "range", lr.range(), rr.range());
            tip(hints, "joinFrom", lr.joinFrom(), rr.joinFrom());
            tip(hints, "joinTo", lr.joinTo(), rr.joinTo());
        } else if (left instanceof Axiom ld && right instanceof Axiom rd) {
            tip(hints, "base", ld.base(), rd.base());
            tip(hints, "certified", String.valueOf(ld.certified()), String.valueOf(rd.certified()));
            tip(hints, "sqlExpression", ld.sqlExpression(), rd.sqlExpression());
        } else if (left instanceof Code lc && right instanceof Code rc) {
            tip(hints, "value", lc.value(), rc.value());
            tip(hints, "codeList", lc.codeList(), rc.codeList());
            tip(hints, "labelZh", lc.labelZh(), rc.labelZh());
        }
        if (hints.isEmpty()) {
            hints.add("内容已变更");
        }
        return hints;
    }

    private static void tip(List<String> hints, String field, String before, String after) {
        String a = before == null ? "" : before;
        String b = after == null ? "" : after;
        if (!a.equals(b)) {
            hints.add(field + ": " + display(a) + " → " + display(b));
        }
    }

    private static String display(String value) {
        return value.isBlank() ? "∅" : value;
    }

    public record Change(String op, String kind, String name, List<String> fields) {
    }

    public record DiffReport(String base, String head, Map<String, Integer> counts, List<Change> changes) {
    }
}
