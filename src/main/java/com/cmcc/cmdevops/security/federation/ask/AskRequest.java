package com.cmcc.cmdevops.security.federation.ask;

import java.util.List;

/**
 * 问数请求。
 *
 * @param conversationId   同一段对话的多次问数传同一个 id；不传时每次问数自成一段
 * @param appId            保留字段（旧应用绑定）；AgentScope 路径忽略
 * @param selectedEntities 新问题的实体提示，或本次消歧选定的一个本体实体名
 * @param resumeRunId      等待用户决策的上一次问数记录号
 * @param confirm          是否接受该记录列出的口径；不能与消歧选择同时提交
 */
public record AskRequest(
        String question, List<Turn> history, String conversationId, String appId, List<String> selectedEntities,
        String resumeRunId, boolean confirm) {

    public AskRequest {
        // history 允许含 null，由 AskRunRecorder 再过滤；这里不 List.copyOf，避免 NPE
        if (history == null) {
            history = List.of();
        }
        resumeRunId = resumeRunId == null || resumeRunId.isBlank() ? null : resumeRunId.strip();
        if (selectedEntities == null) {
            selectedEntities = List.of();
        } else if (resumeRunId != null) {
            // 续跑按原始选项校验，不能让去重或过滤掩盖多选。
            selectedEntities = selectedEntities.stream().toList();
        } else {
            selectedEntities = selectedEntities.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(String::strip)
                    .distinct()
                    .toList();
        }
    }

    public AskRequest(String question, List<Turn> history, String conversationId, String appId,
            List<String> selectedEntities) {
        this(question, history, conversationId, appId, selectedEntities, null, false);
    }

    public AskRequest(String question, List<Turn> history) {
        this(question, history, null, null, List.of());
    }

    public AskRequest(String question, List<Turn> history, String conversationId) {
        this(question, history, conversationId, null, List.of());
    }

    public AskRequest(String question, List<Turn> history, String conversationId, String appId) {
        this(question, history, conversationId, appId, List.of());
    }
}
