package com.cmcc.cmdevops.security.federation.ontology;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder.Term;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyIndex;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService.SparqlResult;
import com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex.Hit;

/**
 * 路径 P3：Voicebox 式自然语言查 OWL TBox。
 * LLM 抽概念短语 → 字面匹配 + Milvus 本体向量链接 → 生成只查 TBox 的 SELECT → 校验并执行。
 * 不做 LLM 总结，不使用 few-shot，不回落整句对齐或 classNeighborhood 模板。
 */
@Service
public class OntologyNlQueryService {

    private static final Pattern FENCE = Pattern.compile("```(?:sparql)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);
    private static final Pattern PHRASE = Pattern.compile("\"([^\"]+)\"|'([^']+)'");

    private final OntologyRepository repository;
    private final OntologyQueryService queryService;
    private final OntologyTermIndex terms;
    private final LlmClient llm;

    public OntologyNlQueryService(
            OntologyRepository repository,
            OntologyQueryService queryService,
            OntologyTermIndex terms,
            LlmClient llm) {
        this.repository = repository;
        this.queryService = queryService;
        this.terms = terms;
        this.llm = llm;
    }

    public NlQueryResult ask(String question, Boolean withInferenceFlag) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question 不能为空");
        }
        boolean withInference = withInferenceFlag == null || withInferenceFlag;
        requireLlm();
        List<String> concepts = extractConcepts(question);
        if (concepts.isEmpty()) {
            return empty(question, withInference, List.of(), List.of(), "未能从问题中抽出概念短语");
        }
        if (!terms.linkingReady() && terms.milvusEnabled()) {
            throw new IllegalStateException("本体向量链接不可用：Milvus ontology_terms 尚未就绪");
        }
        if (!terms.available()) {
            throw new IllegalStateException("本体向量链接不可用：嵌入服务或 Milvus 不可用");
        }
        Snapshot snapshot = repository.snapshot();
        OntologyIndex index = new OntologyIndex(snapshot);
        List<Term> lexicon = BusinessContextBuilder.lexicon(snapshot);
        LinkedHashSet<String> linked = new LinkedHashSet<>();
        for (String phrase : concepts) {
            linked.addAll(literalLink(phrase, lexicon, index));
            try {
                for (Hit hit : terms.search(phrase, 5)) {
                    if (hit.score() >= 0.42 && hit.iri() != null && !hit.iri().isBlank()) {
                        linked.add(hit.iri());
                    }
                }
            } catch (RuntimeException e) {
                throw new IllegalStateException("本体向量链接失败: " + e.getMessage(), e);
            }
        }
        if (linked.isEmpty()) {
            return empty(question, withInference, concepts, List.of(), "未能把概念链接到本体 IRI");
        }
        String neighborhood = neighborhoodText(index, linked);
        String sparql = generateSelect(question, linked, neighborhood);
        sparql = OntologySparqlGuard.requireSafeSelect(sparql);
        SparqlResult result = queryService.select(sparql, withInference);
        return new NlQueryResult(
                "nl-voicebox",
                question,
                new ArrayList<>(linked),
                sparql,
                withInference,
                "ok",
                1.0,
                result,
                List.of(),
                concepts,
                new ArrayList<>(linked));
    }

    private void requireLlm() {
        try {
            Object configured = llm == null ? null : llm.status().get("configured");
            if (!Boolean.TRUE.equals(configured)) {
                throw new IllegalStateException("未配置大模型，无法执行 nl-query");
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("未配置大模型，无法执行 nl-query");
        }
    }

    private List<String> extractConcepts(String question) {
        try {
            String raw = llm.complete(
                    """
                    从用户问题中抽出 OWL 本体概念短语。只输出 JSON 字符串数组，不要解释。
                    不要输出完整问句。
                    """,
                    question);
            return parsePhrases(raw);
        } catch (RuntimeException e) {
            throw new IllegalStateException("抽取概念失败: " + e.getMessage(), e);
        }
    }

    static List<String> parsePhrases(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> phrases = new ArrayList<>();
        Matcher matcher = PHRASE.matcher(raw);
        while (matcher.find()) {
            String phrase = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            if (phrase != null && !phrase.isBlank()) {
                phrases.add(phrase.trim());
            }
        }
        if (phrases.isEmpty()) {
            for (String line : raw.split("[,，\\n]")) {
                String trimmed = line.replace("[", "").replace("]", "").trim();
                if (!trimmed.isBlank() && trimmed.length() < 40) {
                    phrases.add(trimmed);
                }
            }
        }
        return phrases.stream().distinct().toList();
    }

    private static List<String> literalLink(String phrase, List<Term> lexicon, OntologyIndex index) {
        String needle = phrase.trim().toLowerCase(Locale.ROOT);
        List<String> iris = new ArrayList<>();
        for (Term term : lexicon) {
            if (term.text().equals(needle) || term.original().equalsIgnoreCase(phrase.trim())) {
                iris.add(OntologyTermIndex.iriOf(index, term));
            }
        }
        return iris;
    }

    private String neighborhoodText(OntologyIndex index, Set<String> iris) {
        StringBuilder text = new StringBuilder();
        for (String iri : iris) {
            text.append("IRI: <").append(iri).append(">\n");
            var concept = index.concept(iri);
            if (concept != null) {
                text.append("label: ").append(concept.labelZh()).append('\n');
                text.append("comment: ").append(concept.comment()).append('\n');
                try {
                    SparqlResult neighborhood = queryService.select(
                            OntologySparqlTemplates.classNeighborhood(concept.name()), true);
                    text.append("neighborhood: ").append(neighborhood.rows()).append('\n');
                } catch (RuntimeException ignored) {
                    // 邻域查询失败时仍把已链接 IRI 交给下一步
                }
            } else {
                var attribute = index.attribute(iri);
                if (attribute != null) {
                    text.append("label: ").append(attribute.labelZh()).append('\n');
                    text.append("comment: ").append(attribute.comment()).append('\n');
                    text.append("domain: ").append(attribute.domain()).append('\n');
                }
                var relation = index.relation(iri);
                if (relation != null) {
                    text.append("label: ").append(relation.labelZh()).append('\n');
                    text.append("comment: ").append(relation.comment()).append('\n');
                    text.append("domain: ").append(relation.domain()).append(" range: ").append(relation.range()).append('\n');
                }
            }
        }
        return text.toString();
    }

    private String generateSelect(String question, Set<String> iris, String neighborhood) {
        try {
            String raw = llm.complete(
                    """
                    你是 OWL TBox SPARQL 助手。只输出一条 SELECT，不要解释。
                    只查类、数据属性、对象属性、domain/range、label、comment。不要查业务实例，不要 INSERT/DELETE/SERVICE。
                    已链接 IRI：
                    """ + String.join("\n", iris) + "\n邻域：\n" + neighborhood,
                    "问题：" + question);
            return extractSparql(raw);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException("生成 SPARQL 失败: " + e.getMessage(), e);
        }
    }

    private static NlQueryResult empty(
            String question, boolean withInference, List<String> concepts, List<String> linked, String warning) {
        return new NlQueryResult(
                "nl-voicebox",
                question,
                linked,
                null,
                withInference,
                "no_match",
                0,
                new SparqlResult(List.of(), List.of(), false),
                List.of(warning),
                concepts,
                linked);
    }

    public static String extractSparql(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("LLM 未返回 SPARQL");
        }
        Matcher fence = FENCE.matcher(raw);
        if (fence.find()) {
            return fence.group(1).trim();
        }
        String trimmed = raw.trim();
        int at = trimmed.toUpperCase(Locale.ROOT).indexOf("SELECT");
        if (at >= 0) {
            return trimmed.substring(at).trim();
        }
        throw new IllegalArgumentException("无法从模型输出解析 SELECT");
    }

    public record NlQueryResult(
            String path,
            String question,
            List<String> seeds,
            String sparql,
            boolean withInference,
            String alignStatus,
            double alignConfidence,
            SparqlResult result,
            List<String> warnings,
            List<String> concepts,
            List<String> linkedIris) {
    }
}
