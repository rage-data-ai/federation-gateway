package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import java.util.ArrayList;
import java.util.List;

/**
 * 术语嵌入器：将文本映射到向量，供 {@link EmbeddingTermRetriever} 余弦召回。
 */
public interface TermEmbedder {

    /** 实现名：hashing / http 等，便于日志与 steps 溯源。 */
    String name();

    float[] embed(String text);

    /** 批量嵌入；HTTP 实现可一次提交多条，默认逐条回退。 */
    default List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>();
        if (texts == null) {
            return vectors;
        }
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }
}
