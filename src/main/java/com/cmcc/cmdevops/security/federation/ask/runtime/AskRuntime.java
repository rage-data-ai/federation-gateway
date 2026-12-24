package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.AskDag;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import tools.jackson.databind.ObjectMapper;

/**
 * 问数门面：Spring AI Alibaba StateGraph 跑 Dify 风格 DAG。
 * 编排只串联块的入参 / 出参 / outcome；具体处理是显式工具步骤。
 */
@Service
public class AskRuntime {

    private static final Logger log = LoggerFactory.getLogger(AskRuntime.class);
    private static final double DEFAULT_KNOWLEDGE_SHORT_CIRCUIT = 0.92;

    private final Supplier<AskAgentTools> newTools;
    private final AskDag dag;
    private final AskFeedbackStore feedbackStore;

    public AskRuntime(
            OntologyTools ontologyTools,
            OntologyQueryService ontologyQuery,
            QueryService queryService,
            AgentScopeModelFactory models,
            FederationProperties properties,
            ObjectMapper mapper,
            AskFeedbackStore feedbackStore,
            MetadataStore metadataStore,
            MetadataVerifier verifier,
            AskKnowledgeService knowledge,
            AskPromptService prompts) {
        this(ontologyTools, ontologyQuery, queryService, models, properties, mapper, feedbackStore,
                metadataStore, verifier, knowledge, prompts, new AskInsightTool(models, prompts));
    }

    @Autowired
    public AskRuntime(
            OntologyTools ontologyTools,
            OntologyQueryService ontologyQuery,
            QueryService queryService,
            AgentScopeModelFactory models,
            FederationProperties properties,
            ObjectMapper mapper,
            AskFeedbackStore feedbackStore,
            MetadataStore metadataStore,
            MetadataVerifier verifier,
            AskKnowledgeService knowledge,
            AskPromptService prompts,
            AskInsightTool insightTool) {
        this.feedbackStore = feedbackStore;
        OntologyEntityViews views = new OntologyEntityViews(ontologyQuery);
        // 图可共享，工具持有本轮监听器、SQL 范围和查询结果，不能在请求之间复用。
        this.newTools = () -> {
            AskAgentTools tools = new AskAgentTools(ontologyTools, views, ontologyQuery, queryService, mapper,
                    metadataStore, verifier, properties.getAsk().getMinConfidence(), knowledge, prompts);
            tools.setFewShotTopK(properties.getAsk().getFewShotTopK());
            return tools;
        };
        this.dag = new AskDag(insightTool, DEFAULT_KNOWLEDGE_SHORT_CIRCUIT);
    }

    public AnswerabilityChecker.Answerability answerability(String question) {
        return newTools.get().executeAnswerability(question);
    }

    public void ask(AskRequest request, AskListener listener) {
        String user = GatewayUser.current().name();
        AskResume resume = AskResume.resolve(request, user, feedbackStore);
        AskRunRecorder recorder = new AskRunRecorder(request, user, listener, System.currentTimeMillis());
        recorder.setFewShotExamples(resume.fewShotExamples());
        AskDag.Reply reply;
        try {
            boolean continuing = request.resumeRunId() != null || !resume.selectedEntities().isEmpty();
            Map<String, Object> run = new LinkedHashMap<>();
            run.put("runId", recorder.id());
            run.put("conversationId", recorder.conversationId());
            run.put("orchestrator", "spring_ai_alibaba");
            run.put("selectedEntities", resume.selectedEntities());
            run.put("confirm", request.confirm());
            if (continuing) {
                run.put("resumeFrom", "ontology_align");
            }
            if (request.resumeRunId() != null) {
                run.put("resumeRunId", request.resumeRunId());
            }
            recorder.emit("run", run);
            reply = dag.run(request.question().strip(), resume, continuing, newTools.get(), recorder);
        } catch (RuntimeException e) {
            log.warn("问数流程失败 runId={}", recorder.id(), e);
            reply = new AskDag.Reply("error", Map.of("message", "问数流程执行失败，请重新提问"));
        }
        // 先持久化决策点再发送按钮，避免用户点击时父记录尚不可见。
        recorder.recordTerminal(reply.event(), reply.payload());
        try {
            if (feedbackStore != null) {
                feedbackStore.saveRun(recorder.toRun(System.currentTimeMillis()));
            }
        } catch (RuntimeException e) {
            log.warn("问数记录保存失败 runId={}: {}", recorder.id(), e.toString());
            if ("clarify".equals(reply.event())) {
                listener.emit("error", Map.of("message", "未能保存澄清记录，请重新提问"));
                return;
            }
        }
        listener.emit(reply.event(), reply.payload());
    }
}
