package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledge;
import com.cmcc.cmdevops.security.federation.ask.knowledge.KnowledgeQaPair;
import com.cmcc.cmdevops.security.federation.ask.knowledge.KnowledgeVectorIndex;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.HashingTermEmbedder;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskInsightTool;

import tools.jackson.databind.ObjectMapper;

class AskFewShotAcceptanceTest {

    @Test
    void approvedKnowledgeStoresSqlAndInsightPromptContainsQuestionAndSql() {
        KnowledgeVectorIndex index = new KnowledgeVectorIndex(new HashingTermEmbedder(32), null, new ObjectMapper());
        AskKnowledge item = new AskKnowledge(
                7L,
                "高危告警有多少",
                new AskKnowledge.AnswerPair(
                        KnowledgeQaPair.format("高危告警有多少", "12"),
                        "SELECT COUNT(*) FROM ck81.pangu.alert WHERE level >= 3",
                        List.of()),
                Map.of(),
                null,
                AskKnowledge.KIND_SMART_ASK,
                AskKnowledge.APPROVED,
                "tester",
                null,
                null,
                "2026",
                "1.0.0",
                1L,
                1L);
        index.upsert(item);
        List<KnowledgeVectorIndex.Hit> hits = index.search("高危告警有多少", 3);
        assertEquals(1, hits.size());
        assertTrue(hits.get(0).sql().contains("SELECT COUNT(*)"));

        String prompt = AskInsightTool.formatFewShot(List.of(Map.of(
                "question", item.question(),
                "sql", item.answerPair().sql())));
        assertTrue(prompt.contains("问题 + 完整 SQL") || prompt.contains("问题："));
        assertTrue(prompt.contains("高危告警有多少"));
        assertTrue(prompt.contains("SELECT COUNT(*)"));
        assertEquals("ask_knowledge", KnowledgeVectorIndex.COLLECTION);
        index.reindexApproved(List.of(item));
        assertTrue(index.search("高危告警有多少", 3).get(0).sql().contains("SELECT COUNT(*)"));
        assertFalse(prompt.isBlank());
    }
}
