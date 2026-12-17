package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.Function;

import com.cmcc.cmdevops.security.federation.ask.AskListener;

/** Common workflow boundary: input map in, tool output map and outcome out. */
public final class AskFlowNode {
    private AskFlowNode() {}

    private static final Pattern REF = Pattern.compile("\\{\\{#([^#]+)#}}" );

    /** Per-run variable pool; node outputs are the only source for downstream references. */
    public static final class Execution {
        private final Map<String, Object> variables = new LinkedHashMap<>();

        public Execution(Map<String, Object> systemInputs) {
            variables.put("sys", Map.copyOf(systemInputs));
        }

        public Object resolve(String reference) {
            String path = reference.startsWith("{{#") && reference.endsWith("#}}")
                    ? reference.substring(3, reference.length() - 3) : reference;
            Object value = variables;
            for (String part : path.split("\\.")) {
                if (value instanceof Map<?, ?> map) value = map.get(part);
                else if (value instanceof List<?> list) value = list.get(Integer.parseInt(part));
                else throw new IllegalArgumentException("工作流变量路径无效: " + path);
                if (value == null) throw new IllegalArgumentException("工作流变量不存在: " + path);
            }
            return value;
        }

        public Map<String, Object> resolveInputs(Map<String, Object> inputs) {
            Map<String, Object> resolved = new LinkedHashMap<>();
            inputs.forEach((key, value) -> resolved.put(key, resolveValue(value)));
            return resolved;
        }

        private Object resolveValue(Object value) {
            if (value instanceof String string && string.startsWith("{{#") && string.endsWith("#}}")) {
                return resolve(string);
            }
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> resolved = new LinkedHashMap<>();
                map.forEach((key, item) -> resolved.put(String.valueOf(key), resolveValue(item)));
                return resolved;
            }
            if (value instanceof List<?> list) {
                List<Object> resolved = new ArrayList<>();
                list.forEach(item -> resolved.add(resolveValue(item)));
                return resolved;
            }
            return value;
        }
    }

    public record Result(Map<String, Object> outputs, String outcome, String error) {}

    public static Result invoke(
            Execution execution,
            AskListener events,
            String id,
            String title,
            String tool,
            Map<String, Object> inputs,
            Function<Map<String, Object>, Result> call) {
        long started = System.currentTimeMillis();
        Map<String, Object> start = new LinkedHashMap<>();
        start.put("nodeId", id);
        start.put("title", title);
        start.put("type", "tool");
        start.put("tool", tool);
        Map<String, Object> resolvedInputs;
        try {
            resolvedInputs = execution.resolveInputs(inputs);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            Result failed = new Result(Map.of("error", message), "error", message);
            events.emit("node_start", Map.of("nodeId", id, "title", title, "type", "tool", "tool", tool, "inputs", inputs));
            events.emit("node_finish", Map.of("nodeId", id, "title", title, "type", "tool", "tool", tool,
                    "outcome", "error", "durationMs", 0, "inputs", inputs, "outputs", failed.outputs(), "error", message));
            return failed;
        }
        start.put("inputs", resolvedInputs);
        events.emit("node_start", start);
        Result result;
        try {
            result = call.apply(resolvedInputs);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            result = new Result(Map.of("error", message), "error", message);
        }
        Map<String, Object> finish = new LinkedHashMap<>();
        finish.put("nodeId", id);
        finish.put("title", title);
        finish.put("type", "tool");
        finish.put("tool", tool);
        finish.put("outcome", result.outcome());
        finish.put("durationMs", Math.max(0, System.currentTimeMillis() - started));
        finish.put("inputs", resolvedInputs);
        finish.put("outputs", result.outputs());
        if (result.error() != null) finish.put("error", result.error());
        events.emit("node_finish", finish);
        execution.variables.put(id, result.outputs());
        return result;
    }
}
