package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import java.util.List;

/**
 * Dify 风格的块参数声明：每个块都有输入参数和输出参数。
 * 输入用 {@code selector} 指向上游块出参（如 {@code ["sys","question"]}），常量则写 {@code value}。
 */
public final class DifyIo {

    private DifyIo() {
    }

    public record InputParam(String name, String type, List<String> selector, Object value) {

        public static InputParam from(String name, String type, String... selector) {
            return new InputParam(name, type, List.of(selector), null);
        }

        public static InputParam constant(String name, String type, Object value) {
            return new InputParam(name, type, List.of(), value);
        }
    }

    public record OutputParam(String name, String type) {
    }

    public record NodeSpec(
            String id,
            String type,
            String title,
            String tool,
            List<InputParam> inputs,
            List<OutputParam> outputs) {
    }
}
