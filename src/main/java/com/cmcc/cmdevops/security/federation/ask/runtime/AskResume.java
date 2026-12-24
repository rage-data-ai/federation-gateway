package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRun;

/** 从服务端的澄清记录恢复业务决策，不恢复旧的执行范围或 SQL。 */
public record AskResume(
        List<String> selectedEntities,
        List<Map<String, Object>> fewShotExamples,
        List<String> confirmedDefinitions) {

    public static AskResume resolve(AskRequest request, String userName, AskFeedbackStore store) {
        if (request == null || request.question() == null || request.question().isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        String runId = request.resumeRunId();
        if (runId == null) {
            if (request.confirm()) {
                throw new IllegalArgumentException("确认口径必须提供待确认的问数记录号");
            }
            return new AskResume(request.selectedEntities(), List.of(), List.of());
        }

        if (store == null || userName == null || userName.isBlank()) {
            throw unavailable();
        }
        AskRun parent = store.findRun(runId)
                .filter(run -> runId.equals(run.id()) && userName.equals(run.userName()))
                .filter(run -> AskRun.CLARIFY.equals(run.status()))
                .orElseThrow(AskResume::unavailable);
        if (request.conversationId() == null || !request.conversationId().equals(parent.conversationId())
                || !request.question().strip().equals(parent.question())) {
            throw new IllegalArgumentException("续跑必须使用原会话和原问题");
        }
        Map<String, Object> evidence = parent.evidence();
        if (evidence == null || !(evidence.get("clarify") instanceof Map<?, ?> clarify)) {
            throw unavailable();
        }
        var selected = new LinkedHashSet<>(strings(evidence.getOrDefault("selectedEntities", List.of())));
        List<String> definitions = List.of();
        if ("select".equals(clarify.get("action"))) {
            if (request.confirm() || request.selectedEntities().size() != 1) {
                throw new IllegalArgumentException("消歧时只能选择一个候选实体，不能确认口径");
            }
            String name = request.selectedEntities().getFirst();
            if (name == null || name.isBlank() || !(clarify.get("candidates") instanceof List<?> candidates)
                    || candidates.stream().noneMatch(item -> item instanceof Map<?, ?> candidate
                            && name.equals(candidate.get("name")))) {
                throw new IllegalArgumentException("所选实体不在本次消歧候选中");
            }
            selected.add(name);
        } else if ("confirm".equals(clarify.get("action"))) {
            if (!request.confirm() || !request.selectedEntities().isEmpty()) {
                throw new IllegalArgumentException("请明确确认上次展示的口径，不能附带实体选择");
            }
            definitions = strings(clarify.get("definitions"));
            if (definitions.isEmpty()) {
                throw unavailable();
            }
        } else {
            throw new IllegalArgumentException("该记录不能续跑，请修改问题后重新提问");
        }

        // 所有证据都解析成功后再领取，避免无效请求消耗检查点。
        AskResume resume = new AskResume(List.copyOf(selected),
                examples(evidence.getOrDefault("fewShotExamples", List.of())), definitions);
        if (!store.claimClarification(runId, userName)) {
            throw unavailable();
        }
        return resume;
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            throw unavailable();
        }
        return list.stream().map(item -> {
            if (!(item instanceof String text) || text.isBlank()) {
                throw unavailable();
            }
            return text;
        }).toList();
    }

    private static List<Map<String, Object>> examples(Object value) {
        if (!(value instanceof List<?> list)) {
            throw unavailable();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> example)) {
                throw unavailable();
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            example.forEach((key, field) -> {
                if (!(key instanceof String name)) {
                    throw unavailable();
                }
                copy.put(name, field);
            });
            result.add(copy);
        }
        return List.copyOf(result);
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("问数记录不可续跑或已失效，请重新提问");
    }
}
