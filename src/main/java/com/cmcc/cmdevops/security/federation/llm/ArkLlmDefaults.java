package com.cmcc.cmdevops.security.federation.llm;

import java.util.Locale;
import java.util.function.Function;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;

/**
 * 火山方舟按 OpenAI 兼容接入，约定与 spring-ai-alibaba-learn 相同：
 * {@code OPENAI_API_KEY} / {@code OPENAI_BASE_URL} / {@code OPENAI_MODEL}。
 * 未显式指定 {@code LLM_PROTOCOL} 时，出现方舟密钥或方舟地址就改走 openai。
 */
public final class ArkLlmDefaults {

    public static final String BASE_URL = "https://ark.cn-beijing.volces.com/api/v3";
    public static final String DEFAULT_MODEL = "deepseek-v4-flash-ga-260731";

    private ArkLlmDefaults() {
    }

    public static void apply(FederationProperties.Llm llm) {
        apply(llm, System::getenv);
    }

    static void apply(FederationProperties.Llm llm, Function<String, String> env) {
        if (llm == null) {
            return;
        }
        String protocolEnv = trim(env.apply("LLM_PROTOCOL"));
        boolean explicitProtocol = !protocolEnv.isEmpty();
        String arkKey = first(env, "OPENAI_API_KEY", "ARK_API_KEY");
        String anyKey = first(llm.getApiKey(), env, "LLM_API_KEY", "OPENAI_API_KEY", "ARK_API_KEY");
        boolean arkHint = looksLikeArk(llm.getBaseUrl())
                || looksLikeArk(env.apply("OPENAI_BASE_URL"))
                || looksLikeArk(env.apply("LLM_BASE_URL"));
        boolean openaiBlankUrl = "openai".equalsIgnoreCase(protocolEnv) && blank(llm.getBaseUrl()) && !anyKey.isEmpty();
        boolean useArk = arkHint || openaiBlankUrl || (!explicitProtocol && !arkKey.isEmpty());
        if (!useArk) {
            if (blank(llm.getProtocol())) {
                llm.setProtocol("dashscope");
            }
            if (blank(llm.getModel())) {
                llm.setModel("qwen-plus");
            }
            return;
        }
        if (!explicitProtocol || "openai".equalsIgnoreCase(protocolEnv) || blank(llm.getProtocol())) {
            llm.setProtocol("openai");
        }
        if (blank(llm.getApiKey())) {
            llm.setApiKey(anyKey);
        }
        if (blank(llm.getBaseUrl())) {
            String base = first(env, "LLM_BASE_URL", "OPENAI_BASE_URL");
            llm.setBaseUrl(base.isEmpty() ? BASE_URL : base);
        }
        llm.setBaseUrl(openAiBaseUrl(llm.getBaseUrl()));
        if (blank(llm.getModel()) || defaultDashScopeModel(llm.getModel(), env)) {
            String model = first(env, "LLM_MODEL", "OPENAI_MODEL");
            llm.setModel(model.isEmpty() ? DEFAULT_MODEL : model);
        }
    }

    /** 方舟基址以 {@code /api/v3} 结尾；误写成完整 chat 路径时剥掉。 */
    public static String openAiBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            return "";
        }
        String url = baseUrl.strip();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/chat/completions")) {
            url = url.substring(0, url.length() - "/chat/completions".length());
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
        }
        return url;
    }

    public static boolean looksLikeArk(String url) {
        return url != null && url.toLowerCase(Locale.ROOT).contains("volces.com");
    }

    private static boolean defaultDashScopeModel(String model, Function<String, String> env) {
        return "qwen-plus".equals(model) && blank(env.apply("LLM_MODEL")) && blank(env.apply("OPENAI_MODEL"));
    }

    private static String first(Function<String, String> env, String... names) {
        return first("", env, names);
    }

    private static String first(String preferred, Function<String, String> env, String... names) {
        String head = trim(preferred);
        if (!head.isEmpty()) {
            return head;
        }
        for (String name : names) {
            String value = trim(env.apply(name));
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String trim(String value) {
        return value == null ? "" : value.strip();
    }
}
