package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private final AskAgentTools tools;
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
        this.tools = new AskAgentTools(
                ontologyTools,
                views,
                ontologyQuery,
                queryService,
                mapper,
                metadataStore,
                verifier,
                properties.getAsk().getMinConfidence(),
                knowledge,
                prompts);
        this.tools.setFewShotTopK(properties.getAsk().getFewShotTopK());
        this.dag = new AskDag(this.tools, insightTool, DEFAULT_KNOWLEDGE_SHORT_CIRCUIT);
    }

    public AnswerabilityChecker.Answerability answerability(String question) {
        return tools.executeAnswerability(question);
    }

    public void ask(AskRequest request, AskListener listener) {
        if (request == null || request.question() == null || request.question().isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        AskRunRecorder recorder = new AskRunRecorder(
                request, GatewayUser.current().name(), listener, System.currentTimeMillis());
        try {
            Set<String> selected = request.selectedEntities() == null
                    ? Set.of()
                    : new java.util.LinkedHashSet<>(request.selectedEntities());
            runAsk(request.question().strip(), selected, recorder);
        } catch (RuntimeException e) {
            recorder.failed(e);
            recorder.emit("error", Map.of("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            saveRun(recorder);
        }
    }

    private void runAsk(String question, Set<String> selectedEntities, AskRunRecorder recorder) {
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("runId", recorder.id());
        run.put("conversationId", recorder.conversationId());
        run.put("orchestrator", "spring_ai_alibaba");
        if (selectedEntities != null && !selectedEntities.isEmpty()) {
            run.put("selectedEntities", List.copyOf(selectedEntities));
            run.put("resumeFrom", "ontology_align");
        }
        recorder.emit("run", run);
        dag.run(question, selectedEntities, recorder);
    }

    private void saveRun(AskRunRecorder recorder) {
        if (feedbackStore == null) {
            return;
        }
        try {
            feedbackStore.saveRun(recorder.toRun(System.currentTimeMillis()));
        } catch (RuntimeException e) {
            log.warn("问数记录保存失败 runId={}: {}", recorder.id(), e.toString());
        }
    }
}
