package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * OpenAI 兼容 {@code /v1/embeddings} 客户端（NVIDIA NIM / 自建均可）。
 * 默认禁止回退 {@link HashingTermEmbedder}；仅显式传入 fallback 时才允许（单测）。
 */
public final class HttpTermEmbedder implements TermEmbedder {

    private static final Logger log = LoggerFactory.getLogger(HttpTermEmbedder.class);

    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final HttpClient http;
    private final ObjectMapper json;
    private final TermEmbedder fallback;

    public HttpTermEmbedder(String endpoint, String apiKey, String model) {
        this(endpoint, apiKey, model, false);
    }

    /**
     * @param allowFallback {@code true} 仅用于显式注入哈希的遗留/单测路径；生产一律 {@code false}
     */
    public HttpTermEmbedder(String endpoint, String apiKey, String model, boolean allowFallback) {
        this(
                endpoint,
                apiKey,
                model,
                allowFallback ? new HashingTermEmbedder() : null,
                new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    HttpTermEmbedder(
            String endpoint,
            String apiKey,
            String model,
            TermEmbedder fallback,
            ObjectMapper json,
            HttpClient http) {
        this.endpoint = normalize(endpoint);
        this.apiKey = apiKey == null ? "" : apiKey;
        this.model = model == null || model.isBlank() ? "text-embedding-3-small" : model;
        this.fallback = fallback;
        this.json = json;
        this.http = http;
    }

    @Override
    public String name() {
        return "http";
    }

    @Override
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            if (fallback == null) {
                throw new IllegalStateException("embeddings 拒绝空文本（无哈希回退）");
            }
            return fallback.embed("");
        }
        try {
            return request(text);
        } catch (Exception e) {
            if (fallback == null) {
                throw new IllegalStateException("HTTP embedding 失败且禁止回退哈希: " + e, e);
            }
            log.warn("HTTP embedding failed, fallback to {}: {}", fallback.name(), e.toString());
            return fallback.embed(text);
        }
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>();
        if (texts == null || texts.isEmpty()) {
            return vectors;
        }
        int batch = 16;
        for (int start = 0; start < texts.size(); start += batch) {
            List<String> slice = texts.subList(start, Math.min(texts.size(), start + batch));
            try {
                vectors.addAll(requestBatch(slice));
            } catch (Exception e) {
                log.warn("HTTP embedding batch failed, fallback to single: {}", e.toString());
                for (String text : slice) {
                    vectors.add(embed(text));
                }
            }
        }
        return vectors;
    }

    private float[] request(String text) throws IOException, InterruptedException {
        return requestBatch(List.of(text)).get(0);
    }

    private List<float[]> requestBatch(List<String> texts) throws IOException, InterruptedException {
        Object input = texts.size() == 1 ? texts.get(0) : texts;
        Map<String, Object> body = Map.of("model", model, "input", input);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(texts.size() == 1 ? 20 : 60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        int timeoutSeconds = texts.size() == 1 ? 20 : 60;
        HttpResponse<String> response;
        try {
            response = http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString())
                    .orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                    .join();
        } catch (CompletionException e) {
            throw new IOException("embeddings 请求超时或失败: " + e.getCause(), e);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("embeddings HTTP " + response.statusCode() + ": " + abbreviate(response.body()));
        }
        JsonNode root = json.readTree(response.body());
        JsonNode data = root.path("data");
        if (!data.isArray() || data.size() < texts.size()) {
            throw new IOException("embeddings response missing data[]");
        }
        float[][] ordered = new float[texts.size()][];
        for (int i = 0; i < data.size(); i++) {
            JsonNode item = data.get(i);
            int index = item.path("index").isNumber() ? item.path("index").asInt() : i;
            if (index < 0 || index >= ordered.length) {
                throw new IOException("embeddings response index out of range: " + index);
            }
            ordered[index] = readVector(item.path("embedding"));
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int i = 0; i < ordered.length; i++) {
            if (ordered[i] == null) {
                throw new IOException("embeddings response missing embedding[" + i + "]");
            }
            vectors.add(ordered[i]);
        }
        return vectors;
    }

    private static float[] readVector(JsonNode embedding) throws IOException {
        if (!embedding.isArray() || embedding.isEmpty()) {
            throw new IOException("embeddings response missing embedding[]");
        }
        List<Float> values = new ArrayList<>(embedding.size());
        for (JsonNode n : embedding) {
            values.add((float) n.asDouble());
        }
        float[] vector = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            vector[i] = values.get(i);
        }
        return l2Normalize(vector);
    }

    private static String normalize(String endpoint) {
        String base = endpoint == null ? "" : endpoint.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String lower = base.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/embeddings")) {
            return base;
        }
        if (lower.endsWith("/v1")) {
            return base + "/embeddings";
        }
        return base + "/v1/embeddings";
    }

    private static float[] l2Normalize(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += v * v;
        }
        if (sum <= 1e-12) {
            return vector;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
        return vector;
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 180 ? body : body.substring(0, 180) + "…";
    }
}
