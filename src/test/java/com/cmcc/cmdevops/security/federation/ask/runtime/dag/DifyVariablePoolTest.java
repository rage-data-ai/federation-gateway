package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.InputParam;

class DifyVariablePoolTest {

    @Test
    void resolvesSelectorAndConstantInputs() {
        OverAllState state = new OverAllState(Map.of(
                "sys", Map.of("question", "高危告警"),
                "ontology_align", Map.of("seed", "Alert", "outcome", "continue")));
        Map<String, Object> resolved = DifyVariablePool.resolveInputs(
                state,
                List.of(
                        InputParam.from("query", "string", "sys", "question"),
                        InputParam.from("className", "string", "ontology_align", "seed"),
                        InputParam.constant("topK", "number", 5)));
        assertEquals("高危告警", resolved.get("query"));
        assertEquals("Alert", resolved.get("className"));
        assertEquals(5, resolved.get("topK"));
    }

    @Test
    void resolvesListIndexSelector() {
        OverAllState state = new OverAllState(Map.of(
                "ontology_align", Map.of("concepts", List.of("Alert", "Asset"))));
        Object value = DifyVariablePool.resolveSelector(
                DifyVariablePool.snapshot(state), List.of("ontology_align", "concepts", "1"));
        assertEquals("Asset", value);
    }

    @Test
    void missingSelectorFails() {
        OverAllState state = new OverAllState(Map.of("sys", Map.of("question", "q")));
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> DifyVariablePool.resolveInputs(
                        state, List.of(InputParam.from("seed", "string", "ontology_align", "seed"))));
        assertTrue(error.getMessage().contains("ontology_align.seed"));
    }

    @Test
    void snapshotAndInvalidSelectors() {
        assertTrue(DifyVariablePool.snapshot(null).isEmpty());
        assertTrue(DifyVariablePool.resolveInputs(new OverAllState(Map.of()), null).isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> DifyVariablePool.resolveSelector(Map.of(), List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> DifyVariablePool.resolveSelector(Map.of("sys", "q"), List.of("sys", "question")));
        assertTrue(DifyVariablePool.describeInputs(null, Map.of()).isEmpty());
        assertTrue(DifyVariablePool.describeOutputs(null, Map.of()).isEmpty());
    }

    @Test
    void describesDeclaredInputAndOutputParams() {
        List<Map<String, Object>> inputs = DifyVariablePool.describeInputs(
                List.of(InputParam.from("query", "string", "sys", "question")),
                Map.of("query", "高危告警"));
        assertEquals("query", inputs.get(0).get("name"));
        assertEquals(List.of("sys", "question"), inputs.get(0).get("selector"));
        assertEquals("高危告警", inputs.get(0).get("value"));

        List<Map<String, Object>> outputs = DifyVariablePool.describeOutputs(
                List.of(new DifyIo.OutputParam("seed", "string")),
                Map.of("seed", "Alert"));
        assertEquals("seed", outputs.get(0).get("name"));
        assertEquals("Alert", outputs.get(0).get("value"));
    }
}
