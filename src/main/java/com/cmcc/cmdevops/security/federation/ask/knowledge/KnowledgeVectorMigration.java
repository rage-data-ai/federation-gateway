package com.cmcc.cmdevops.security.federation.ask.knowledge;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时把已审核知识写入 {@code ask_knowledge}（含 {@code sql}）。
 * 旧集合若缺 {@code sql} 会先按新 schema 重建，再从知识正本重写，避免 few-shot 为空。
 */
@Component
public class KnowledgeVectorMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeVectorMigration.class);

    private final AskKnowledgeStore store;
    private final KnowledgeVectorIndex vectors;

    public KnowledgeVectorMigration(AskKnowledgeStore store, KnowledgeVectorIndex vectors) {
        this.store = store;
        this.vectors = vectors;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<AskKnowledge> approved = store.list(AskKnowledge.APPROVED);
            vectors.reindexApproved(approved);
        } catch (RuntimeException e) {
            log.warn("重写 ask_knowledge 失败: {}", e.toString());
        }
    }
}
