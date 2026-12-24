package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder.Term;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.ontology.OntologyMutatedEvent;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;

/**
 * 本体语义概念向量默认常写：label / comment / alias → {@link OntologyEmbeddingStore}（及可选 pgvector）。
 * 不设 Voicebox 式 {@code search.semantic.enabled} 开关。
 */
@Component
public class OntologyEmbeddingIndexer {

    private static final Logger log = LoggerFactory.getLogger(OntologyEmbeddingIndexer.class);

    private final OntologyRepository repository;
    private final TermEmbedder embedder;
    private final OntologyEmbeddingStore store;
    private final PgvectorTermRetriever pgvector;
    private final com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex milvusTerms;

    @Autowired
    public OntologyEmbeddingIndexer(
            OntologyRepository repository,
            FederationProperties properties,
            OntologyEmbeddingStore store,
            PgvectorTermRetriever pgvector,
            com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex milvusTerms) {
        this.repository = repository;
        this.embedder = OntologyTools.termEmbedderOf(properties);
        this.store = store;
        this.pgvector = pgvector;
        this.milvusTerms = milvusTerms;
    }

    OntologyEmbeddingIndexer(
            OntologyRepository repository,
            TermEmbedder embedder,
            OntologyEmbeddingStore store,
            PgvectorTermRetriever pgvector) {
        this(repository, embedder, store, pgvector, null);
    }

    OntologyEmbeddingIndexer(
            OntologyRepository repository,
            TermEmbedder embedder,
            OntologyEmbeddingStore store,
            PgvectorTermRetriever pgvector,
            com.cmcc.cmdevops.security.federation.ontology.OntologyTermIndex milvusTerms) {
        this.repository = repository;
        this.embedder = embedder;
        this.store = store;
        this.pgvector = pgvector;
        this.milvusTerms = milvusTerms;
    }

    @EventListener
    public void onOntologyMutated(OntologyMutatedEvent ignored) {
        Thread.startVirtualThread(() -> {
            try {
                reindex();
            } catch (RuntimeException e) {
                log.warn("本体术语向量后台重建失败: {}", e.toString());
            }
        });
    }

    /** 从当前 Snapshot 重建并持久化术语向量。未配嵌入 endpoint 时跳过（禁止哈希）。 */
    public OntologyEmbeddingIndex reindex() {
        if (embedder == null) {
            log.warn("未配置嵌入 endpoint，跳过本体术语向量重建（禁止本地哈希）");
            return OntologyEmbeddingIndex.rebuild(List.of(), null, null);
        }
        List<Term> lexicon = BusinessContextBuilder.lexicon(repository.snapshot());
        OntologyEmbeddingIndex.clearMemoryCache();
        OntologyEmbeddingIndex index = OntologyEmbeddingIndex.rebuild(lexicon, embedder, store);
        if (pgvector != null && pgvector.enabled()) {
            pgvector.upsert(lexicon, embedder);
        }
        if (milvusTerms != null) {
            try {
                milvusTerms.rebuild(repository.snapshot());
            } catch (RuntimeException e) {
                log.warn("同步 ontology_terms 失败: {}", e.toString());
                throw e;
            }
        }
        log.info("ontology embedding index persisted (terms={}, fingerprint={})", index.size(), index.fingerprint());
        return index;
    }
}
