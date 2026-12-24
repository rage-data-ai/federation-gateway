package com.cmcc.cmdevops.security.federation.llm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.anthropic.AnthropicChatModel;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import jakarta.annotation.PostConstruct;

/**
 * 控制台「模型」配置与轻量补全（P3 / 提示词起草 /llm/test）。
 * 实现全部走 AgentScope 客户端（DashScope / OpenAI 兼容 / Anthropic 兼容），不再依赖 LangChain4j。
 */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    private final FederationProperties.Llm config;
    private final LlmSettingsStore settingsStore;
    private volatile Model model;

    @Autowired
    public LlmClient(FederationProperties properties, LlmSettingsStore settingsStore) {
        this(properties.getLlm(), settingsStore);
    }

    LlmClient(FederationProperties.Llm config, LlmSettingsStore settingsStore) {
        this.config = config;
        this.settingsStore = settingsStore;
    }

    private LlmClient(FederationProperties.Llm config, Model model) {
        this.config = config;
        this.settingsStore = null;
        this.model = model;
    }

    /** 使用现成的 AgentScope 模型实例，不读取配置。 */
    public static LlmClient of(Model model) {
        FederationProperties.Llm config = new FederationProperties.Llm();
        config.setProtocol("custom");
        config.setBaseUrl("custom");
        config.setModel(model.getModelName() == null ? model.getClass().getSimpleName() : model.getModelName());
        return new LlmClient(config, model);
    }

    @PostConstruct
    public void init() {
        ArkLlmDefaults.apply(config);
        if (settingsStore == null) {
            return;
        }
        Settings saved = settingsStore.read();
        if (saved == null) {
            return;
        }
        apply(saved, true);
    }

    public Map<String, Object> status() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("configured", config.isConfigured());
        status.put("protocol", config.getProtocol());
        status.put("baseUrl", config.getBaseUrl());
        status.put("model", config.getModel());
        return status;
    }

    /** 给配置界面用，不返回密钥本身。 */
    public synchronized Map<String, Object> view() {
        Map<String, Object> view = new LinkedHashMap<>(status());
        view.put("apiKeySet", !config.getApiKey().isBlank());
        return view;
    }

    public synchronized Map<String, Object> update(Settings settings) {
        apply(settings, false);
        model = null;
        write();
        return view();
    }

    /** 用当前填写的值试一次调用，不保存。密钥留空时沿用已保存的密钥。 */
    public String test(Settings settings) {
        FederationProperties.Llm trial = copy(config);
        fill(trial, settings, false);
        requireConfigured(trial);
        try {
            return completeWith(build(trial), "只回复 ok", "ping");
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(AnthropicResponseGuard.explain(e), e);
        }
    }

    public Model model() {
        if (!config.isConfigured()) {
            throw new IllegalStateException("未配置大模型：请点左侧「模型」填写协议、接口地址和模型名");
        }
        Model current = model;
        if (current == null) {
            synchronized (this) {
                if (model == null) {
                    model = build(config);
                }
                current = model;
            }
        }
        return current;
    }

    public String complete(String system, String user) {
        try {
            return completeWith(model(), system, user);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(AnthropicResponseGuard.explain(e), e);
        }
    }

    private static String completeWith(Model chat, String system, String user) {
        List<Msg> messages = new ArrayList<>();
        if (system != null && !system.isBlank()) {
            messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent(system).build());
        }
        messages.add(Msg.builder().role(MsgRole.USER).textContent(user == null ? "" : user).build());
        ChatResponse last = chat.stream(messages, List.of(), GenerateOptions.builder().build()).blockLast();
        String reply = replyText(last);
        if (reply == null || reply.isBlank()) {
            last = chat.stream(messages, List.of(), GenerateOptions.builder().build()).blockLast();
            reply = replyText(last);
        }
        return reply == null ? "" : reply.strip();
    }

    /** 正式回答为空时，使用思考内容里带 JSON 的部分。思考模型常把正文留空。 */
    static String replyText(ChatResponse response) {
        if (response == null || response.getContent() == null) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        String thinkingWithJson = null;
        for (var block : response.getContent()) {
            if (block instanceof TextBlock textBlock) {
                String piece = textBlock.getText();
                if (piece != null && !piece.isBlank()) {
                    if (text.length() > 0) {
                        text.append('\n');
                    }
                    text.append(piece);
                }
            } else if (block instanceof ThinkingBlock thinkingBlock) {
                String thinking = thinkingBlock.getThinking();
                if (thinking != null && thinking.indexOf('{') >= 0) {
                    thinkingWithJson = thinking;
                }
            }
        }
        if (text.length() > 0) {
            return text.toString();
        }
        if (thinkingWithJson != null) {
            log.info("大模型正式回答为空，改用思考内容中的 JSON");
            return thinkingWithJson;
        }
        return null;
    }

    private void apply(Settings settings, boolean fromFile) {
        fill(config, settings, fromFile);
    }

    private static void fill(FederationProperties.Llm target, Settings settings, boolean fromFile) {
        String protocol = settings.protocol() == null || settings.protocol().isBlank()
                ? "openai"
                : settings.protocol().strip().toLowerCase(Locale.ROOT);
        if (!protocol.equals("openai") && !protocol.equals("anthropic") && !protocol.equals("dashscope")) {
            throw new IllegalArgumentException("协议只支持 dashscope、openai 或 anthropic");
        }
        target.setProtocol(protocol);
        target.setBaseUrl(settings.baseUrl() == null ? "" : settings.baseUrl().strip());
        target.setModel(settings.model() == null ? "" : settings.model().strip());
        if (fromFile || (settings.apiKey() != null && !settings.apiKey().isBlank())) {
            target.setApiKey(settings.apiKey() == null ? "" : settings.apiKey().strip());
        }
        if (!fromFile) {
            requireConfigured(target);
        }
    }

    private static void requireConfigured(FederationProperties.Llm target) {
        if (!target.isConfigured()) {
            throw new IllegalArgumentException("请填写接口地址和模型名");
        }
    }

    private void write() {
        settingsStore.write(new Settings(config.getProtocol(), config.getBaseUrl(), config.getApiKey(), config.getModel()));
    }

    private static FederationProperties.Llm copy(FederationProperties.Llm source) {
        FederationProperties.Llm copy = new FederationProperties.Llm();
        copy.setProtocol(source.getProtocol());
        copy.setBaseUrl(source.getBaseUrl());
        copy.setApiKey(source.getApiKey());
        copy.setModel(source.getModel());
        copy.setTemperature(source.getTemperature());
        copy.setMaxTokens(source.getMaxTokens());
        copy.setTimeoutSeconds(source.getTimeoutSeconds());
        return copy;
    }

    /** 按协议构造 AgentScope 模型；问数 {@code AgentScopeModelFactory} 与本客户端共用。 */
    public static Model build(FederationProperties.Llm config) {
        GenerateOptions options = GenerateOptions.builder()
                .temperature(config.getTemperature())
                .maxTokens(config.getMaxTokens())
                .executionConfig(ExecutionConfig.builder()
                        .timeout(Duration.ofSeconds(config.getTimeoutSeconds()))
                        .build())
                .build();
        String protocol = config.getProtocol() == null ? "" : config.getProtocol().toLowerCase(Locale.ROOT);
        Model model = switch (protocol) {
            case "dashscope" -> {
                DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                        .apiKey(resolveDashScopeKey(config))
                        .modelName(config.getModel())
                        .stream(false)
                        .defaultOptions(options);
                if (config.getBaseUrl() != null && !config.getBaseUrl().isBlank()) {
                    builder.baseUrl(config.getBaseUrl().strip());
                }
                yield builder.build();
            }
            case "openai" -> OpenAIChatModel.builder()
                    .apiKey(config.getApiKey())
                    .modelName(config.getModel())
                    .baseUrl(ArkLlmDefaults.openAiBaseUrl(config.getBaseUrl()))
                    .stream(false)
                    .generateOptions(options)
                    .build();
            case "anthropic" -> AnthropicChatModel.builder()
                    .apiKey(config.getApiKey())
                    .modelName(config.getModel())
                    .baseUrl(anthropicBaseUrl(config.getBaseUrl()))
                    .stream(false)
                    .defaultOptions(options)
                    .build();
            default -> throw new IllegalStateException(
                    "不支持的大模型协议: " + config.getProtocol() + "，可选 dashscope、openai、anthropic");
        };
        // Anthropic 等路径可能把 tool content 写成非 JSON；Toolkit 校验依赖 content
        return new ToolCallContentNormalizingModel(model);
    }

    private static String resolveDashScopeKey(FederationProperties.Llm config) {
        String key = config.getApiKey();
        if (key == null || key.isBlank()) {
            key = System.getenv("DASHSCOPE_API_KEY");
        }
        return key == null ? "" : key.trim();
    }

    /**
     * Anthropic 兼容网关基址：以 {@code /v1/} 结尾。
     * 用户常填 {@code …/anthropic} 或官方 {@code https://api.anthropic.com}。
     */
    static String anthropicBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "https://api.anthropic.com/v1/";
        }
        String url = baseUrl.strip();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/v1")) {
            return url + "/";
        }
        return url + "/v1/";
    }

    public record Settings(String protocol, String baseUrl, String apiKey, String model) {
    }
}
