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
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex;
import com.cmcc.cmdevops.security.federation.ontology.r2rml.R2rmlTboxWriter.OnConflict;

/**
 * 从直接映射或上传的 R2RML 推 OWL TBox，投影 {@code fed:} 注解，并同步写入 Milvus。
 * R2RML 原文不保存。
 */
@Service
public class R2rmlOntologyService {

    private final MetadataStore metadata;
    private final OntologyRepository repository;
    private final OntologyStore store;
    private final OntologyTermIndex terms;
    private final FederationProperties properties;

    public R2rmlOntologyService(
            MetadataStore metadata,
            OntologyRepository repository,
            OntologyStore store,
            OntologyTermIndex terms,
            FederationProperties properties) {
        this.metadata = metadata;
        this.repository = repository;
        this.store = store;
        this.terms = terms;
        this.properties = properties;
    }

    public record GenerateRequest(
            String catalog, String schema, List<String> tables, String onConflict, Boolean dryRun) {
    }

    public record ImportRequest(String r2rml, String catalog, String schema, String onConflict) {
    }

    public record Result(String r2rml, R2rmlDiff diff, boolean dryRun) {
    }

    public Result generate(GenerateRequest request) {
        if (request == null || blank(request.catalog()) || blank(request.schema())) {
            throw new IllegalArgumentException("请指定 catalog 和 schema");
        }
        List<TableSnapshot> selected = selectTables(request);
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("没有匹配的已采集元数据表");
        }
        DirectMappingGenerator.Generated generated =
                DirectMappingGenerator.generate(properties.getR2rml().baseIri(), selected);
        if (Boolean.TRUE.equals(request.dryRun())) {
            return new Result(generated.r2rml(), new R2rmlDiff(generated.notes()), true);
        }
        Result applied = apply(generated.r2rml(), request.catalog(), request.schema(), request.onConflict(), generated.r2rml());
        List<R2rmlDiff.Item> items = new ArrayList<>(generated.notes());
        items.addAll(applied.diff().items());
        return new Result(generated.r2rml(), new R2rmlDiff(items), false);
    }

    public Result importMapping(ImportRequest request) {
        if (request == null || blank(request.r2rml())) {
            throw new IllegalArgumentException("请上传或粘贴 R2RML");
        }
        return apply(request.r2rml(), request.catalog(), request.schema(), request.onConflict(), null);
    }

    public void rebuildMilvus() {
        terms.rebuild(repository.snapshot());
    }

    private Result apply(String r2rml, String catalog, String schema, String onConflict, String generated) {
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
                        properties.getR2rml().baseIri());
                if (plan[0].failed()) {
                    throw new IllegalStateException(plan[0].failReason());
                }
            });
            terms.rebuild(repository.snapshot());
            return new Result(generated, new R2rmlDiff(plan[0].diff()), false);
        } catch (RuntimeException e) {
            repository.restoreTurtle(before);
            throw e;
        }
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

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
