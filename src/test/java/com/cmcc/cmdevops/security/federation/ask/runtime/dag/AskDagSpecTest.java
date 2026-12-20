package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.NodeSpec;

class AskDagSpecTest {

    @Test
    void everyBlockDeclaresInputsAndOutputs() {
        assertFalse(AskDag.specs().isEmpty());
        for (NodeSpec spec : AskDag.specs()) {
            assertFalse(spec.inputs().isEmpty(), spec.id() + " 缺少输入参数");
            assertFalse(spec.outputs().isEmpty(), spec.id() + " 缺少输出参数");
            spec.inputs().forEach(input -> assertTrue(
                    (input.selector() != null && !input.selector().isEmpty()) || input.value() != null,
                    spec.id() + "." + input.name() + " 既无 selector 也无常量"));
        }
    }
}
