package com.cmcc.cmdevops.security.federation.ask.feedback;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.Turn;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.EntityHit;

/**
 * 旁路记录一次问数：事件照常转发给调用方，同时留下问题、对话历史、回答和证据。
 */
public final class AskRunRecorder implements AskListener {

    /** 结果预览只留前几行作证据，完整结果随时可以用 SQL 重跑。 */
    static final int EVIDENCE_ROWS = 20;

    private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final AskListener delegate;
    private final String id = UUID.randomUUID().toString();
    private final String conversationId;
    private final String userName;
    private final String appId;
    private final String question;
    private final List<Turn> history;
    private final long startedAt;

    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final List<Object> sqls = new ArrayList<>();
    private final List<Object> nodeRuns = new ArrayList<>();
    private List<?> fewShotExamples = List.of();
    private String status;
    private String answer;
    private String sql;
    private String error;

    public AskRunRecorder(AskRequest request, String userName, AskListener delegate, long now) {
        this.delegate = delegate;
        this.userName = userName;
        this.appId = request.appId() == null || request.appId().isBlank() ? null : request.appId().strip();
        this.question = request.question().strip();
        this.history = request.history() == null
                ? List.of()
                : request.history().stream().filter(turn -> turn != null && turn.content() != null).toList();
        String requested = request.conversationId();
        this.conversationId = requested != null && CONVERSATION_ID.matcher(requested).matches() ? requested : id;
        this.startedAt = now;
    }

    public String id() {
        return id;
    }

    public String conversationId() {
        return conversationId;
    }

    /** 续跑跳过知识检索，再次等待用户决策时沿用上次示例。 */
    public void setFewShotExamples(List<Map<String, Object>> examples) {
        fewShotExamples = List.copyOf(examples);
    }

    @Override
    public void emit(String event, Object data) {
        capture(event, data);
        delegate.emit(event, data);
    }

    /** 终态先记录，待运行落库后由调用方发送。 */
    public void recordTerminal(String event, Map<String, Object> payload) {
        capture(event, payload);
    }

    public AskRun toRun(long now) {
        if (!sqls.isEmpty()) {
            evidence.put("sqls", List.copyOf(sqls));
        }
        if (!nodeRuns.isEmpty()) {
            evidence.put("nodeRuns", List.copyOf(nodeRuns));
        }
        Map<String, Object> snapshot = new LinkedHashMap<>(evidence);
        if (AskRun.CLARIFY.equals(status)) {
            snapshot.put("fewShotExamples", fewShotExamples);
        }
        return new AskRun(id, conversationId, userName, appId, question, history,
                status == null ? AskRun.ERROR : status, answer, sql, snapshot,
                status == null && error == null ? "问数没有产生回答" : error,
                startedAt, Math.max(0, now - startedAt));
    }

    private void capture(String event, Object data) {
        switch (event) {
            case "run" -> {
                if (data instanceof Map<?, ?> payload) {
                    copy(payload, "resumeRunId");
                    copy(payload, "selectedEntities");
                    copy(payload, "confirm");
                }
            }
            case "align", "ontology" -> {
                if (data instanceof Map<?, ?> payload) {
                    if (payload.get("context") instanceof BusinessContext context) {
                        evidence.put("entities", context.matches().stream().map(EntityHit::name).distinct().toList());
                    } else if (payload.get("hits") instanceof List<?> hits) {
                        evidence.put("hits", hits);
                    }
                }
            }
            case "tbox" -> {
                if (data instanceof Map<?, ?> payload) {
                    copy(payload, "concepts");
                    copy(payload, "sparql");
                }
            }
            case "sql" -> sqls.add(data);
            case "node_finish" -> {
                if (data instanceof Map<?, ?> payload) {
                    if ("knowledge".equals(payload.get("nodeId"))
                            && payload.get("outputs") instanceof Map<?, ?> outputs
                            && outputs.get("fewShotExamples") instanceof List<?> examples) {
                        fewShotExamples = List.copyOf(examples);
                    }
                    Map<String, Object> run = new LinkedHashMap<>();
                    run.put("nodeId", payload.get("nodeId"));
                    run.put("title", payload.get("title"));
                    run.put("type", payload.get("type"));
                    run.put("outcome", payload.get("outcome"));
                    run.put("durationMs", payload.get("durationMs"));
                    run.put("inputs", payload.get("inputs"));
                    run.put("outputs", payload.get("outputs"));
                    run.put("inputParams", payload.get("inputParams"));
                    run.put("outputParams", payload.get("outputParams"));
                    if (payload.get("error") != null) {
                        run.put("error", payload.get("error"));
                    }
                    nodeRuns.add(run);
                }
            }
            case "answer" -> {
                status = AskRun.ANSWERED;
                if (data instanceof Map<?, ?> payload) {
                    Object textAnswer = payload.get("answer");
                    if (textAnswer == null) {
                        textAnswer = payload.get("text");
                    }
                    answer = text(textAnswer);
                    sql = text(payload.get("sql"));
                    copy(payload, "caliber");
                    copy(payload, "partial");
                    copy(payload, "steps");
                    copy(payload, "columns");
                    copy(payload, "rowCount");
                    if (payload.get("rows") instanceof List<?> rows) {
                        evidence.put("rows", rows.stream().limit(EVIDENCE_ROWS).toList());
                    }
                }
            }
            case "clarify" -> {
                status = AskRun.CLARIFY;
                evidence.put("clarify", data);
            }
            case "error" -> {
                status = AskRun.ERROR;
                error = data instanceof Map<?, ?> payload ? text(payload.get("message")) : text(data);
            }
            default -> {
                // 其余事件只是过程展示，不作为证据留存
            }
        }
    }

    private void copy(Map<?, ?> payload, String key) {
        Object value = payload.get(key);
        if (value != null) {
            evidence.put(key, value);
        }
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
