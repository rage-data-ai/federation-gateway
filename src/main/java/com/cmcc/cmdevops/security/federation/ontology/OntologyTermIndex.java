package com.cmcc.cmdevops.security.federation.ontology;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.cmcc.cmdevops.security.federation.ask.embed.AskEmbedSettings;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder.Term;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyIndex;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.TermEmbedder;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.vector.MilvusRestClients;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 本体术语向量，写入 Milvus 集合 {@code ontology_terms}（COSINE）。
 * 向量文本沿用现有 lexicon，每条记录带元素的完整 IRI。
 */
@Component
public class OntologyTermIndex {

    public static final String COLLECTION = "ontology_terms";
    public static final String DENSE_FIELD = "dense_vector";

    private static final Logger log = LoggerFactory.getLogger(OntologyTermIndex.class);

    private final AskEmbedSettings embedSettings;
    private final RestClient milvus;
    private final ObjectMapper json;
    private final Map<String, MemoryRow> memory;
    private volatile TermEmbedder embedder;
    private volatile int dim;
    private volatile boolean collectionReady;
    private volatile boolean milvusReady;
    private volatile String lastError;
    private final ExecutorService rebuilds = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ontology-terms-rebuild");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public OntologyTermIndex(
            FederationProperties properties, ObjectMapper objectMapper, AskEmbedSettings embedSettings) {
        this.json = objectMapper;
        this.embedSettings = embedSettings;
        String uri = properties.getVector().getMilvusUri();
        boolean milvusEnabled = uri != null && !uri.isBlank();
        this.milvus = milvusEnabled
                ? MilvusRestClients.create(
                        uri,
                        properties.getVector().getMilvusUsername(),
                        properties.getVector().getMilvusPassword())
                : null;
        this.memory = milvusEnabled ? Map.of() : new ConcurrentHashMap<>();
        reloadEmbedder();
    }

    /** 单测：milvus 为 null 时走内存。 */
    public OntologyTermIndex(TermEmbedder embedder, RestClient milvus, ObjectMapper objectMapper) {
        this.embedSettings = null;
        this.embedder = embedder;
        this.dim = embedder == null ? 0 : embedder.embed("dimension-probe").length;
        this.milvus = milvus;
        this.json = objectMapper;
        this.memory = milvus == null ? new ConcurrentHashMap<>() : Map.of();
        this.milvusReady = milvus == null;
        this.lastError = null;
    }

    public synchronized void reloadEmbedder() {
        collectionReady = false;
        if (embedSettings == null) {
            if (embedder != null) {
                this.dim = embedder.embed("dimension-probe").length;
            }
            return;
        }
        if (!embedSettings.configured()) {
            this.embedder = null;
            this.dim = 0;
            return;
        }
        try {
            TermEmbedder next = embedSettings.requireEmbedderForMilvus();
            this.embedder = next;
            this.dim = next == null ? 0 : (embedSettings.dim() > 0 ? embedSettings.dim() : next.embed("dimension-probe").length);
        } catch (RuntimeException e) {
            this.embedder = null;
            this.dim = 0;
            log.warn("本体术语嵌入探测失败: {}", e.toString());
        }
    }

    public boolean available() {
        return embedder != null && (milvus != null || memory != null);
    }

    public boolean milvusEnabled() {
        return milvus != null;
    }

    public String lastError() {
        return lastError;
    }

    public void requireReady() {
        if (embedder == null) {
            throw new IllegalStateException("嵌入服务不可用，无法写入本体向量");
        }
        if (milvus == null && memory == null) {
            throw new IllegalStateException("Milvus 不可用，无法写入本体向量");
        }
    }

    private boolean memoryMode() {
        return milvus == null && memory != null;
    }

    public int count() {
        if (memoryMode()) {
            return memory.size();
        }
        try {
            ensureCollection();
            String response = post("/v2/vectordb/entities/query", Map.of(
                    "collectionName", COLLECTION,
                    "filter", "id != \"\"",
                    "outputFields", List.of("id"),
                    "limit", 16384));
            JsonNode data = json.readTree(response).path("data");
            return data.isArray() ? data.size() : 0;
        } catch (Exception e) {
            lastError = e.toString();
            throw new IllegalStateException("无法读取 Milvus ontology_terms 条数: " + e.getMessage(), e);
        }
    }

    /** 生成本体和启动时先把写入结果交出去，向量重建放到后台，避免上万条术语把请求堵住。 */
    public void rebuildAsync(Snapshot snapshot) {
        rebuilds.execute(() -> {
            try {
                rebuild(snapshot);
            } catch (RuntimeException e) {
                lastError = e.toString();
                log.error("ontology_terms 后台重建失败: {}", e.toString());
            }
        });
    }

    public void rebuild(Snapshot snapshot) {
        requireReady();
        List<Term> lexicon = BusinessContextBuilder.lexicon(snapshot);
        log.info("ontology_terms rebuild start terms={}", lexicon.size());
        OntologyIndex index = new OntologyIndex(snapshot);
        if (memoryMode()) {
            memory.clear();
        } else {
            try {
                post("/v2/vectordb/collections/drop", Map.of("collectionName", COLLECTION));
            } catch (RuntimeException ignored) {
                // 集合可能尚不存在
            }
            collectionReady = false;
            ensureCollection();
        }
        List<String> originals = new ArrayList<>(lexicon.size());
        for (Term term : lexicon) {
            originals.add(term.original());
        }
        List<float[]> vectors = embedder.embedAll(originals);
        if (vectors.size() != lexicon.size()) {
            throw new IllegalStateException("嵌入条数与术语条数不一致");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < lexicon.size(); i++) {
            Term term = lexicon.get(i);
            String iri = iriOf(index, term);
            float[] dense = vectors.get(i);
            String id = idOf(iri, term.source(), term.original());
            if (memoryMode()) {
                memory.put(id, new MemoryRow(iri, term.original(), term.kind(), dense));
            } else {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", id);
                row.put("iri", iri);
                row.put("text", term.original());
                row.put("kind", term.kind());
                row.put(DENSE_FIELD, toList(dense));
                rows.add(row);
            }
        }
        if (!memoryMode() && !rows.isEmpty()) {
            int chunk = 256;
            for (int start = 0; start < rows.size(); start += chunk) {
                post("/v2/vectordb/entities/upsert", Map.of(
                        "collectionName", COLLECTION,
                        "data", rows.subList(start, Math.min(rows.size(), start + chunk))));
            }
        }
        milvusReady = true;
        lastError = null;
        log.info("ontology_terms rebuilt terms={}", lexicon.size());
    }

    public List<Hit> search(String text, int limit) {
        if (embedder == null) {
            throw new IllegalStateException(lastError == null ? "本体向量不可用" : lastError);
        }
        float[] query = embedder.embed(text);
        if (memoryMode()) {
            return memory.values().stream()
                    .map(row -> new Hit(row.iri(), row.text(), HashingTermEmbedder.cosine(query, row.dense())))
                    .sorted(Comparator.comparingDouble(Hit::score).reversed())
                    .limit(Math.max(1, limit))
                    .toList();
        }
        try {
            ensureCollection();
            try {
                post("/v2/vectordb/collections/load", Map.of("collectionName", COLLECTION));
            } catch (RuntimeException ignored) {
                // already loaded
            }
            String response = post("/v2/vectordb/entities/search", Map.of(
                    "collectionName", COLLECTION,
                    "data", List.of(toList(query)),
                    "annsField", DENSE_FIELD,
                    "limit", Math.max(1, limit),
                    "outputFields", List.of("iri", "text", "kind")));
            return parseHits(response);
        } catch (RuntimeException e) {
            lastError = e.toString();
            throw e;
        }
    }

    public boolean linkingReady() {
        return embedder != null && lastError == null && (memoryMode() || milvusReady);
    }

    static String iriOf(OntologyIndex index, Term term) {
        return switch (term.kind()) {
            case "concept" -> {
                var concept = index.concept(term.entity());
                yield concept == null ? OntologyVocabulary.resolveIri(term.entity()) : concept.iri();
            }
            case "attribute" -> {
                var attribute = index.attribute(term.entity());
                yield attribute == null ? OntologyVocabulary.resolveIri(term.entity()) : attribute.iri();
            }
            case "relation" -> {
                var relation = index.relation(term.entity());
                yield relation == null ? OntologyVocabulary.resolveIri(term.entity()) : relation.iri();
            }
            default -> OntologyVocabulary.resolveIri(term.entity());
        };
    }

    private void ensureCollection() {
        if (collectionReady || milvus == null) {
            return;
        }
        synchronized (this) {
            if (collectionReady) {
                return;
            }
            if (dim <= 0) {
                throw new IllegalStateException("嵌入维度未知");
            }
            if (!collectionExists()) {
                createCollection();
            }
            collectionReady = true;
        }
    }

    private boolean collectionExists() {
        try {
            String response = post("/v2/vectordb/collections/describe", Map.of("collectionName", COLLECTION));
            JsonNode fields = json.readTree(response).path("data").path("fields");
            return fields.isArray() && !fields.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    private void createCollection() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("autoID", false);
        schema.put("enableDynamicField", false);
        schema.put("fields", List.of(
                varchar("id", 128, true),
                varchar("iri", 1024, false),
                varchar("text", 2000, false),
                varchar("kind", 32, false),
                Map.of(
                        "fieldName", DENSE_FIELD,
                        "dataType", "FloatVector",
                        "elementTypeParams", Map.of("dim", String.valueOf(dim)))));
        post("/v2/vectordb/collections/create", Map.of(
                "collectionName", COLLECTION,
                "schema", schema,
                "indexParams", List.of(Map.of(
                        "fieldName", DENSE_FIELD,
                        "indexName", "dense_idx",
                        "metricType", "COSINE",
                        "indexType", "AUTOINDEX"))));
    }

    private static Map<String, Object> varchar(String name, int max, boolean primary) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("fieldName", name);
        field.put("dataType", "VarChar");
        field.put("elementTypeParams", Map.of("max_length", String.valueOf(max)));
        if (primary) {
            field.put("isPrimary", true);
        }
        return field;
    }

    private String post(String path, Object body) {
        String response = milvus.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        try {
            JsonNode root = json.readTree(response);
            int code = root.path("code").asInt(0);
            if (code != 0) {
                throw new IllegalStateException("Milvus " + path + " 失败: " + response);
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("解析 Milvus 响应失败: " + response, e);
        }
        return response == null ? "" : response;
    }

    private List<Hit> parseHits(String response) {
        try {
            JsonNode data = json.readTree(response).path("data");
            List<Hit> hits = new ArrayList<>();
            if (data.isArray()) {
                for (JsonNode row : data) {
                    String iri = row.path("iri").asString("");
                    String text = row.path("text").asString("");
                    JsonNode entity = row.path("entity");
                    if (entity.isObject()) {
                        if (iri.isBlank()) {
                            iri = entity.path("iri").asString("");
                        }
                        if (text.isBlank()) {
                            text = entity.path("text").asString("");
                        }
                    }
                    double score = row.has("distance") ? row.path("distance").asDouble() : row.path("score").asDouble();
                    hits.add(new Hit(iri, text, score));
                }
            }
            return hits;
        } catch (Exception e) {
            throw new IllegalStateException("解析 ontology_terms 检索结果失败", e);
        }
    }

    private static List<Double> toList(float[] vector) {
        List<Double> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add((double) value);
        }
        return values;
    }

    private static String idOf(String iri, String source, String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((iri + "|" + source + "|" + text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (Exception e) {
            return Integer.toHexString((iri + source + text).hashCode());
        }
    }

    private record MemoryRow(String iri, String text, String kind, float[] dense) {
    }

    public record Hit(String iri, String text, double score) {
    }
}
