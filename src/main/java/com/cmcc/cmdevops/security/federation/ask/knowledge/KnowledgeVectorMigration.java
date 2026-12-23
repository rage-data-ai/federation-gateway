package com.cmcc.cmdevops.security.federation.ask.knowledge;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 把已审核知识迁入 {@code ask_knowledge_v2}。条数一致后检索走新集合；旧集合保留。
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
            vectors.migrateApproved(approved);
        } catch (RuntimeException e) {
            log.warn("迁移 ask_knowledge_v2 失败，旧集合保留: {}", e.toString());
        }
    }
}
