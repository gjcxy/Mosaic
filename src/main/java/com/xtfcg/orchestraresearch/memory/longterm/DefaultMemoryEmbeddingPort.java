package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import org.springframework.stereotype.Component;

import java.util.List;

/** 默认嵌入端口：复用知识库的 EmbeddingService（同一模型与维度）。 */
@Component
public class DefaultMemoryEmbeddingPort implements MemoryEmbeddingPort {

    private final EmbeddingService embeddingService;

    public DefaultMemoryEmbeddingPort(EmbeddingService embeddingService) {
        this.embeddingService = embeddingService;
    }

    @Override
    public float[] embed(String text) {
        var vectors = embeddingService.embed(List.of(text));
        if (vectors == null || vectors.isEmpty()) {
            throw new IllegalStateException("embedding returned empty");
        }
        return vectors.get(0);
    }
}
