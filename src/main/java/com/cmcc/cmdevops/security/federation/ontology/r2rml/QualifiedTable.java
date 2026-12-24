package com.cmcc.cmdevops.security.federation.ontology.r2rml;

/** {@code rr:tableName} 限定名拆分。不足三段时用请求中的 catalog、schema 补齐。 */
public record QualifiedTable(String catalog, String schema, String table) {

    public String qualified() {
        return catalog + "." + schema + "." + table;
    }

    public static QualifiedTable parse(String tableName, String catalog, String schema) {
        if (tableName == null || tableName.isBlank()) {
            return null;
        }
        String raw = tableName.trim();
        if ((raw.startsWith("\"") && raw.endsWith("\"")) || (raw.startsWith("`") && raw.endsWith("`"))) {
            raw = raw.substring(1, raw.length() - 1);
        }
        String[] parts = raw.split("\\.");
        if (parts.length >= 3) {
            return new QualifiedTable(parts[0], parts[1], String.join(".", java.util.Arrays.copyOfRange(parts, 2, parts.length)));
        }
        if (parts.length == 2 && notBlank(catalog)) {
            return new QualifiedTable(catalog.trim(), parts[0], parts[1]);
        }
        if (parts.length == 1 && notBlank(catalog) && notBlank(schema)) {
            return new QualifiedTable(catalog.trim(), schema.trim(), parts[0]);
        }
        return null;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
