package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.Locale;

import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.ArkLlmDefaults;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.llm.LlmSettingsStore;

import io.agentscope.core.model.Model;

/**
 * 从网关「模型」配置构造 AgentScope 聊天模型（dashscope / openai / anthropic）。
 * 与 {@link LlmClient} 共用同一套协议分支，避免问数路径写死 DashScope。
 */
@Component
public class AgentScopeModelFactory {

    private final FederationProperties.Llm config;
    private final LlmSettingsStore settingsStore;

    public AgentScopeModelFactory(FederationProperties properties, LlmSettingsStore settingsStore) {
        this.config = properties.getLlm();
        this.settingsStore = settingsStore;
    }

    public boolean configured() {
        syncFromStore();
        String protocol = protocol();
        String model = modelName();
        if (model == null || model.isBlank()) {
            return false;
        }
        if ("dashscope".equals(protocol)) {
            String key = apiKey();
            return key != null && !key.isBlank();
        }
        String key = config.getApiKey();
        String base = config.getBaseUrl();
        return key != null && !key.isBlank() && base != null && !base.isBlank();
    }

    public Model create() {
        if (!configured()) {
            throw new IllegalStateException(
                    "未配置大模型：请在「模型」中填写协议、apiKey、model（dashscope 可省略 baseUrl；openai/anthropic 需 baseUrl）");
        }
        return LlmClient.build(config);
    }

    public String modelId() {
        return protocol() + ":" + modelName();
    }

    private void syncFromStore() {
        if (settingsStore == null) {
            ArkLlmDefaults.apply(config);
            return;
        }
        LlmClient.Settings saved = settingsStore.read();
        if (saved == null) {
            ArkLlmDefaults.apply(config);
            return;
        }
        if (saved.apiKey() != null && !saved.apiKey().isBlank()) {
            config.setApiKey(saved.apiKey());
        }
        if (saved.model() != null && !saved.model().isBlank()) {
            config.setModel(saved.model());
        }
        if (saved.baseUrl() != null && !saved.baseUrl().isBlank()) {
            config.setBaseUrl(saved.baseUrl());
        }
        if (saved.protocol() != null && !saved.protocol().isBlank()) {
            config.setProtocol(saved.protocol());
        }
    }

    private String protocol() {
        String protocol = config.getProtocol();
        if (protocol == null || protocol.isBlank()) {
            return "dashscope";
        }
        return protocol.trim().toLowerCase(Locale.ROOT);
    }

    private String apiKey() {
        String key = config.getApiKey();
        if (key == null || key.isBlank()) {
            key = System.getenv("DASHSCOPE_API_KEY");
        }
        return key == null ? "" : key.trim();
    }

    private String modelName() {
        String model = config.getModel();
        if (model == null || model.isBlank()) {
            return "";
        }
        String trimmed = model.trim();
        if (trimmed.startsWith("dashscope:")) {
            return trimmed.substring("dashscope:".length());
        }
        return trimmed;
    }
}
