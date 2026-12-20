package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.InputParam;

/**
 * Dify 变量池：{@code sys} 与各块 id 下挂该块出参。下游只通过 selector 取上游出参。
 */
public final class DifyVariablePool {

    private DifyVariablePool() {
    }

    public static Map<String, Object> snapshot(OverAllState state) {
        Map<String, Object> pool = new LinkedHashMap<>();
        if (state == null) {
            return pool;
        }
        state.data().forEach((key, value) -> {
            if (key != null && !key.startsWith("_graph_")) {
                pool.put(key, value);
            }
        });
        return pool;
    }

    public static Map<String, Object> resolveInputs(OverAllState state, List<InputParam> params) {
        Map<String, Object> pool = snapshot(state);
        Map<String, Object> resolved = new LinkedHashMap<>();
        if (params == null) {
            return resolved;
        }
        for (InputParam param : params) {
            resolved.put(param.name(), resolveParam(pool, param));
        }
        return resolved;
    }

    public static Object resolveSelector(Map<String, Object> pool, List<String> selector) {
        if (selector == null || selector.isEmpty()) {
            throw new IllegalArgumentException("工作流变量选择器为空");
        }
        Object value = pool;
        String path = String.join(".", selector);
        for (String part : selector) {
            if (value instanceof Map<?, ?> map) {
                value = map.get(part);
            } else if (value instanceof List<?> list) {
                value = list.get(Integer.parseInt(part));
            } else {
                throw new IllegalArgumentException("工作流变量路径无效: " + path);
            }
            if (value == null) {
                throw new IllegalArgumentException("工作流变量不存在: " + path);
            }
        }
        return value;
    }

    public static List<Map<String, Object>> describeInputs(List<InputParam> params, Map<String, Object> resolved) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (params == null) {
            return rows;
        }
        for (InputParam param : params) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", param.name());
            row.put("type", param.type());
            if (param.selector() != null && !param.selector().isEmpty()) {
                row.put("selector", param.selector());
            }
            row.put("value", resolved == null ? null : resolved.get(param.name()));
            rows.add(row);
        }
        return rows;
    }

    public static List<Map<String, Object>> describeOutputs(List<DifyIo.OutputParam> params, Map<String, Object> outputs) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (params == null) {
            return rows;
        }
        for (DifyIo.OutputParam param : params) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", param.name());
            row.put("type", param.type());
            row.put("value", outputs == null ? null : outputs.get(param.name()));
            rows.add(row);
        }
        return rows;
    }

    private static Object resolveParam(Map<String, Object> pool, InputParam param) {
        if (param.selector() != null && !param.selector().isEmpty()) {
            return resolveSelector(pool, param.selector());
        }
        return param.value();
    }
}
