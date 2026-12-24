package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;

/**
 * 把生成或导入时写入本体的 R2RML 原文存成 Turtle 文件，便于回看和下载。
 */
@Component
public class R2rmlFileStore {

    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final Path dir;

    @Autowired
    public R2rmlFileStore(FederationProperties properties) {
        this(resolveDir(properties));
    }

    R2rmlFileStore(Path dir) {
        this.dir = dir;
    }

    public SavedMapping save(String catalog, String schema, String r2rml) {
        if (r2rml == null || r2rml.isBlank()) {
            throw new IllegalArgumentException("R2RML 不能为空");
        }
        try {
            Files.createDirectories(dir);
            String stamp = STAMP.format(Instant.now()) + "-" + Integer.toHexString(ThreadLocalRandom.current().nextInt());
            String fileName = stamp + "__" + safe(catalog, "catalog") + "__" + safe(schema, "schema") + ".ttl";
            Path file = dir.resolve(fileName);
            Files.writeString(file, r2rml, StandardCharsets.UTF_8);
            return infoOf(file);
        } catch (IOException e) {
            throw new IllegalStateException("无法保存 R2RML 文件: " + e.getMessage(), e);
        }
    }

    public List<SavedMapping> list() {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            List<SavedMapping> files = new ArrayList<>();
            stream.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".ttl"))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString(), Comparator.reverseOrder()))
                    .forEach(path -> files.add(infoOf(path)));
            return files;
        } catch (IOException e) {
            throw new IllegalStateException("无法列出 R2RML 文件: " + e.getMessage(), e);
        }
    }

    public String read(String id) {
        Path file = resolveId(id);
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 R2RML 文件: " + e.getMessage(), e);
        }
    }

    public Path resolveId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("R2RML 文件 id 不能为空");
        }
        String name = id.strip();
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new IllegalArgumentException("R2RML 文件 id 非法");
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".ttl")) {
            name = name + ".ttl";
        }
        Path file = dir.resolve(name).normalize();
        if (!file.startsWith(dir.normalize()) || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("找不到 R2RML 文件: " + id);
        }
        return file;
    }

    private SavedMapping infoOf(Path file) {
        String fileName = file.getFileName().toString();
        String id = fileName.endsWith(".ttl") ? fileName.substring(0, fileName.length() - 4) : fileName;
        String catalog = "";
        String schema = "";
        String stem = id;
        String[] parts = stem.split("__", 3);
        if (parts.length == 3) {
            catalog = parts[1];
            schema = parts[2];
        }
        long bytes = 0;
        String savedAt = "";
        try {
            bytes = Files.size(file);
            savedAt = Files.getLastModifiedTime(file).toInstant().toString();
        } catch (IOException ignored) {
            // 列表仍返回文件名
        }
        return new SavedMapping(id, fileName, catalog, schema, bytes, savedAt);
    }

    private static String safe(String value, String fallback) {
        String raw = value == null || value.isBlank() ? fallback : value.strip();
        String cleaned = raw.replaceAll("[^\\w\\u4e00-\\u9fff.-]+", "_");
        return cleaned.isBlank() ? fallback : cleaned;
    }

    private static Path resolveDir(FederationProperties properties) {
        Path store = Path.of(properties.getOntologyStore());
        Path parent = store.getParent();
        return parent == null ? Path.of("data/r2rml") : parent.resolve("r2rml");
    }

    public record SavedMapping(
            String id, String fileName, String catalog, String schema, long bytes, String savedAt) {
    }
}
