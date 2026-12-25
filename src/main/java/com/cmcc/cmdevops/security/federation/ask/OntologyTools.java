package com.cmcc.cmdevops.security.federation.ask;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder.Term;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.FileOntologyEmbeddingStore;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.HttpTermEmbedder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.NgramTermRetriever;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEmbeddingStore;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.PgvectorTermRetriever;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.TermEmbedder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyIndex;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyPathFinder;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;


/**
 * Ontology 智能体的只读工具。只回答业务语义：概念、属性、码值、关系路径、公理；
 */
@Component
public class OntologyTools {

    public static final String STATUS_OK = "ok";
    public static final String STATUS_AMBIGUOUS = "ambiguous";
    public static final String STATUS_NO_MATCH = "no_match";

    private final OntologyRepository repository;
    private final OntologyPathFinder pathFinder;
    private final OntologyEntityViews views;
    private final BusinessContextBuilder contextBuilder;

    @Autowired
    public OntologyTools(
            OntologyRepository repository,
            OntologyQueryService queryService,
            FederationProperties properties,
            OntologyEmbeddingStore embeddingStore,
            PgvectorTermRetriever pgvector) {
        this(
                repository,
                queryService,
                properties.getAsk().getMaxPathDepth(),
                termEmbedderOf(properties),
                embeddingStore,
                pgvector);
    }

    OntologyTools(OntologyRepository repository, OntologyQueryService queryService, int maxDepth) {
        this(repository, queryService, maxDepth, null, (OntologyEmbeddingStore) null, null);
    }

    OntologyTools(OntologyRepository repository, OntologyQueryService queryService, int maxDepth, TermEmbedder embedder) {
        this(repository, queryService, maxDepth, embedder, (OntologyEmbeddingStore) null, null);
    }

    OntologyTools(
            OntologyRepository repository,
            OntologyQueryService queryService,
            int maxDepth,
            TermEmbedder embedder,
            Path embeddingCacheDir) {
        this(
                repository,
                queryService,
                maxDepth,
                embedder,
                embeddingCacheDir == null ? null : new FileOntologyEmbeddingStore(embeddingCacheDir),
                null);
    }

    OntologyTools(
            OntologyRepository repository,
            OntologyQueryService queryService,
            int maxDepth,
            TermEmbedder embedder,
            OntologyEmbeddingStore embeddingStore) {
        this(repository, queryService, maxDepth, embedder, embeddingStore, null);
    }

    OntologyTools(
            OntologyRepository repository,
            OntologyQueryService queryService,
            int maxDepth,
            TermEmbedder embedder,
            OntologyEmbeddingStore embeddingStore,
            PgvectorTermRetriever pgvector) {
        this.repository = repository;
        this.pathFinder = new OntologyPathFinder(maxDepth);
        this.views = new OntologyEntityViews(queryService);
        this.contextBuilder =
                new BusinessContextBuilder(repository, pathFinder, views, embedder, embeddingStore, pgvector);
    }

    /**
     * 未配置嵌入 endpoint 时返回 {@code null}（禁止本地哈希冒充语义向量）。
     * 已配置时使用 HTTP 嵌入，失败直接抛错，不回退哈希。
     */
    public static TermEmbedder termEmbedderOf(FederationProperties properties) {
        String endpoint = properties.getAsk().getEmbedEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            return null;
        }
        return new HttpTermEmbedder(
                endpoint,
                properties.getAsk().getEmbedApiKey(),
                properties.getAsk().getEmbedModel(),
                false);
    }

    public static Path embedCacheDirOf(FederationProperties properties) {
        String configured = properties.getAsk().getEmbedCacheDir();
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim());
        }
        Path store = Path.of(properties.getOntologyStore() == null ? "data/tdb2" : properties.getOntologyStore());
        Path parent = store.getParent();
        return parent == null ? Path.of("data/ontology-embeddings") : parent.resolve("ontology-embeddings");
    }

    public List<ConceptSummary> listConcepts() {
        var snapshot = repository.snapshot();
        return snapshot.concepts().stream()
                .map(c -> new ConceptSummary(c.name(), AskLabels.concept(c, snapshot.attributes()), c.aliases(), c.table()))
                .toList();
    }

    public List<EntityHit> searchEntities(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return List.of();
        }
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        List<EntityHit> hits = new ArrayList<>();
        for (Term term : BusinessContextBuilder.lexicon(repository.snapshot())) {
            double score;
            if (term.text().equals(needle)) {
                score = term.quality();
            } else if (term.text().contains(needle) || needle.contains(term.text())) {
                score = term.quality() * 0.6;
            } else if (needle.length() >= 2 && term.text().length() >= 2
                    && levenshtein(term.text(), needle) <= 1) {
                // 轻量模糊召回（编辑距离 ≤1），弥补无向量检索时的近邻词
                score = term.quality() * 0.35;
            } else {
                TermEmbedder embedder = contextBuilder.termEmbedder();
                if (embedder != null) {
                    double embedSim =
                            HashingTermEmbedder.cosine(embedder.embed(needle), embedder.embed(term.text()));
                    if (embedSim >= 0.45) {
                        score = term.quality() * (0.35 + 0.45 * embedSim);
                    } else {
                        double sim = NgramTermRetriever.cosine(
                                NgramTermRetriever.grams(needle), NgramTermRetriever.grams(term.text()));
                        if (sim < 0.55) {
                            continue;
                        }
                        score = term.quality() * (0.3 + 0.4 * sim);
                    }
                } else {
                    double sim = NgramTermRetriever.cosine(
                            NgramTermRetriever.grams(needle), NgramTermRetriever.grams(term.text()));
                    if (sim < 0.55) {
                        continue;
                    }
                    score = term.quality() * (0.3 + 0.4 * sim);
                }
            }
            hits.add(new EntityHit(term.entity(), term.kind(), term.label(), term.original(), term.source(),
                    BusinessContextBuilder.round(score)));
        }
        Map<String, EntityHit> best = new LinkedHashMap<>();
        hits.stream()
                .sorted(Comparator.comparingDouble(EntityHit::score).reversed())
                .forEach(hit -> best.putIfAbsent(hit.name(), hit));
        return best.values().stream().limit(10).toList();
    }

    public Object describeEntity(String name) {
        Snapshot snapshot = repository.snapshot();
        OntologyIndex index = new OntologyIndex(snapshot);
        if (index.concepts.containsKey(name)) {
            return views.conceptView(index, name);
        }
        if (index.attributes.containsKey(name)) {
            return OntologyEntityViews.attributeView(index, index.attributes.get(name));
        }
        if (index.relations.containsKey(name)) {
            return OntologyEntityViews.relationView(index, index.relations.get(name));
        }
        if (index.defined.containsKey(name)) {
            return OntologyEntityViews.definedView(index, index.defined.get(name));
        }
        Code code = index.codes.get(name);
        if (code != null) {
            return OntologyEntityViews.codeView(index, code);
        }
        return Map.of("error", "本体中没有实体 " + name + "，请先用 searchEntities 检索");
    }

    public List<JoinPath> findPaths(String from, String to) {
        return pathFinder.findPaths(new OntologyIndex(repository.snapshot()), from, to);
    }

    public List<AxiomView> listAxioms() {
        OntologyIndex index = new OntologyIndex(repository.snapshot());
        return index.defined.values().stream()
                .map(defined -> OntologyEntityViews.definedView(index, defined))
                .toList();
    }

    public BusinessContext getBusinessContext(String question) {
        return contextBuilder.businessContext(question, Set.of());
    }

    public AnswerabilityChecker.Answerability checkAnswerable(String question) {
        BusinessContext context = contextBuilder.businessContext(question, Set.of());
        AnswerabilityChecker.Answerability result = AnswerabilityChecker.check(context, listConcepts(), 0.5);
        List<String> uncovered = AnswerabilityChecker.uncoveredPhrases(question, context);
        if (!uncovered.isEmpty() && !result.answerable()) {
            List<String> gaps = new ArrayList<>(result.gaps());
            gaps.add("可能未覆盖：" + String.join("、", uncovered));
            return new AnswerabilityChecker.Answerability(
                    result.answerable(), result.coverage(), result.status(),
                    result.matchedTerms(), gaps, result.suggestion());
        }
        return result;
    }

    /**
     * @param extraEntities 恢复检索时补充的实体名，与问题中的词面命中合并
     */
    public BusinessContext businessContext(String question, Set<String> extraEntities) {
        return contextBuilder.businessContext(question, extraEntities);
    }

    /**
     * 只用多轮工具 Agent 选定的实体构造上下文，不再做词面匹配（歧义已由 Agent 消解）。
     */
    public BusinessContext contextOf(Set<String> entities) {
        return contextBuilder.contextOf(entities);
    }

    public record ConceptSummary(String name, String labelZh, List<String> aliases, String table) {
    }

    public record EntityHit(String name, String kind, String labelZh, String matchedText, String matchedBy, double score) {
    }

    /** concept/attribute/column 是这个码值唯一所属的概念及其码值列，生成 SQL 时只能用在这一列上。 */
    public record CodeView(
            String name,
            String codeList,
            String value,
            String labelZh,
            List<String> aliases,
            String concept,
            String attribute,
            String column) {
    }

    public record AttributeView(
            String name,
            String labelZh,
            List<String> aliases,
            String comment,
            String domain,
            String column,
            String datatype,
            String unit,
            boolean identifier,
            String codeList,
            List<CodeView> codes) {
    }

    public record ConceptView(
            String name,
            String labelZh,
            List<String> aliases,
            String comment,
            String parent,
            List<String> subConcepts,
            String table,
            String timeColumn,
            boolean largeTable,
            boolean certified,
            List<AttributeView> attributes,
            List<String> relations,
            List<String> axioms) {
    }

    public record RelationView(
            String name,
            String labelZh,
            List<String> aliases,
            String comment,
            String domain,
            String range,
            String join,
            String inverse,
            boolean transitive,
            boolean functional) {
    }

    public record AxiomView(
            String name,
            String labelZh,
            List<String> aliases,
            String comment,
            String base,
            String baseTable,
            List<String> conditions,
            String sqlCondition,
            String definitionText,
            String sqlExpression,
            boolean certified) {
    }

    public record PathStep(String relation, String labelZh, String from, String to, String join, boolean reversed) {
    }

    public record JoinPath(String from, String to, List<PathStep> steps) {
    }

    public record BusinessContext(
            String status,
            double confidence,
            List<EntityHit> matches,
            List<ConceptView> concepts,
            List<AttributeView> attributes,
            List<RelationView> relations,
            List<AxiomView> axioms,
            List<CodeView> codes,
            List<JoinPath> paths,
            List<String> warnings,
            List<String> unresolved) {
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev;
            prev = curr;
            curr = swap;
        }
        return prev[b.length()];
    }
}
