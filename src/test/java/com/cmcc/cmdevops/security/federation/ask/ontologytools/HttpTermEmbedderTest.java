package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

class HttpTermEmbedderTest {

    @Test
    void arkBaseUrlUsesApiV3Embeddings() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        HttpServer server = server(path, """
                {"data":[{"index":0,"embedding":[3.0,4.0]}]}
                """);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v3";
            HttpTermEmbedder embedder = new HttpTermEmbedder(base, "k", "doubao-embedding");
            float[] vector = embedder.embed("顾客");
            assertEquals("/api/v3/embeddings", path.get());
            assertEquals(2, vector.length);
            assertEquals(0.6f, vector[0], 1e-5);
            assertEquals(0.8f, vector[1], 1e-5);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void visionModelUsesMultimodalEndpoint() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"data\":{\"embedding\":[0.0,5.0]}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v3";
            HttpTermEmbedder embedder = new HttpTermEmbedder(base, "k", "doubao-embedding-vision-250615");
            float[] vector = embedder.embed("查询");
            assertEquals("/api/v3/embeddings/multimodal", path.get());
            assertTrue(body.get().contains("\"type\":\"text\""));
            assertEquals(0.0f, vector[0], 1e-5);
            assertEquals(1.0f, vector[1], 1e-5);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiV1StillAppendsEmbeddings() {
        assertEquals(
                "https://api.openai.com/v1/embeddings",
                HttpTermEmbedder.normalize("https://api.openai.com/v1", "text-embedding-3-small"));
        assertEquals(
                "https://open.bigmodel.cn/api/paas/v4/embeddings",
                HttpTermEmbedder.normalize(
                        "https://open.bigmodel.cn/api/paas/v4/embeddings", "embedding-3"));
    }

    private static HttpServer server(AtomicReference<String> path, String json) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            byte[] response = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();
        return server;
    }
}
