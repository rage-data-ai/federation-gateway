package com.cmcc.cmdevops.security.federation.ontology;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder;

/**
 * 启动后若 {@code ontology_terms} 为空或条数与 lexicon 不一致，向量化一次现有本体。
 * 失败只记录错误，不影响启动。
 */
@Component
public class OntologyTermIndexStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OntologyTermIndexStartup.class);

    private final OntologyRepository repository;
    private final OntologyTermIndex terms;

    public OntologyTermIndexStartup(OntologyRepository repository, OntologyTermIndex terms) {
        this.repository = repository;
        this.terms = terms;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int lexicon = BusinessContextBuilder.lexicon(repository.snapshot()).size();
            int stored;
            try {
                stored = terms.count();
            } catch (RuntimeException e) {
                stored = -1;
            }
            if (stored != lexicon) {
                terms.rebuildAsync(repository.snapshot());
            }
        } catch (RuntimeException e) {
            log.error("启动时写入 ontology_terms 失败，nl-query 向量链接将返回错误: {}", e.toString());
        }
    }
}
