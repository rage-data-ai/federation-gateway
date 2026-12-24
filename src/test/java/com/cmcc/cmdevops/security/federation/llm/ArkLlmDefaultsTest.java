package com.cmcc.cmdevops.security.federation.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;

class ArkLlmDefaultsTest {

    @Test
    void keepsDashScopeWhenNoArkSignal() {
        FederationProperties.Llm llm = new FederationProperties.Llm();
        ArkLlmDefaults.apply(llm, env(Map.of()));
        assertEquals("dashscope", llm.getProtocol());
        assertEquals("qwen-plus", llm.getModel());
        assertEquals("", llm.getBaseUrl());
    }

    @Test
    void openaiKeySelectsArkDefaults() {
        FederationProperties.Llm llm = new FederationProperties.Llm();
        llm.setApiKey("ark-key");
        ArkLlmDefaults.apply(llm, env(Map.of("OPENAI_API_KEY", "ark-key")));
        assertEquals("openai", llm.getProtocol());
        assertEquals(ArkLlmDefaults.BASE_URL, llm.getBaseUrl());
        assertEquals(ArkLlmDefaults.DEFAULT_MODEL, llm.getModel());
        assertEquals("ark-key", llm.getApiKey());
    }

    @Test
    void explicitOpenaiWithoutUrlUsesArk() {
        FederationProperties.Llm llm = new FederationProperties.Llm();
        llm.setProtocol("openai");
        llm.setApiKey("volcano");
        llm.setModel("doubao-seed-1-6");
        ArkLlmDefaults.apply(llm, env(Map.of("LLM_PROTOCOL", "openai", "LLM_API_KEY", "volcano")));
        assertEquals("openai", llm.getProtocol());
        assertEquals(ArkLlmDefaults.BASE_URL, llm.getBaseUrl());
        assertEquals("doubao-seed-1-6", llm.getModel());
    }

    @Test
    void explicitDashScopeWinsOverOpenaiKey() {
        FederationProperties.Llm llm = new FederationProperties.Llm();
        llm.setProtocol("dashscope");
        llm.setApiKey("dash-key");
        llm.setModel("qwen-plus");
        ArkLlmDefaults.apply(llm, env(Map.of(
                "LLM_PROTOCOL", "dashscope",
                "OPENAI_API_KEY", "ark-key",
                "LLM_API_KEY", "dash-key")));
        assertEquals("dashscope", llm.getProtocol());
        assertEquals("qwen-plus", llm.getModel());
        assertEquals("", llm.getBaseUrl());
    }

    @Test
    void stripsChatCompletionsSuffix() {
        assertEquals(
                ArkLlmDefaults.BASE_URL,
                ArkLlmDefaults.openAiBaseUrl(ArkLlmDefaults.BASE_URL + "/chat/completions/"));
    }

    private static Function<String, String> env(Map<String, String> values) {
        return values::get;
    }
}
