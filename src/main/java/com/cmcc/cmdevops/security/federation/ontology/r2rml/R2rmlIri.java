package com.cmcc.cmdevops.security.federation.ontology.r2rml;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 直接映射 IRI：catalog、schema、表名、列名分别百分号编码后拼接。
 * 生成结果在 {@code #} 之后仍可含 {@code /}，Turtle 中必须写成完整 {@code <...>}。
 */
public final class R2rmlIri {

    private R2rmlIri() {
    }

    public static String encode(String value) {
        if (value == null) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xff;
            if (isUnreserved(c)) {
                out.append((char) c);
            } else {
                out.append('%');
                String hex = Integer.toHexString(c).toUpperCase();
                if (hex.length() == 1) {
                    out.append('0');
                }
                out.append(hex);
            }
        }
        return out.toString();
    }

    public static String classIri(String base, String catalog, String schema, String table) {
        return base + encode(catalog) + "/" + encode(schema) + "/" + encode(table);
    }

    public static String datatypePropertyIri(String base, String catalog, String schema, String table, String column) {
        return classIri(base, catalog, schema, table) + "#" + encode(column);
    }

    public static String objectPropertyIri(
            String base, String catalog, String schema, String table, List<String> fkColumns) {
        String joined = fkColumns.stream().map(R2rmlIri::encode).collect(Collectors.joining(";"));
        return classIri(base, catalog, schema, table) + "#ref-" + joined;
    }

    public static String subjectTemplate(
            String base, String catalog, String schema, String table, List<String> primaryKey) {
        StringBuilder template = new StringBuilder(classIri(base, catalog, schema, table));
        for (int i = 0; i < primaryKey.size(); i++) {
            String column = primaryKey.get(i);
            template.append(i == 0 ? "/" : ";");
            template.append(encode(column)).append("={").append(column).append("}");
        }
        return template.toString();
    }

    public static String qualifiedTable(String catalog, String schema, String table) {
        return catalog + "." + schema + "." + table;
    }

    private static boolean isUnreserved(int c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-'
                || c == '_'
                || c == '.'
                || c == '~';
    }
}
