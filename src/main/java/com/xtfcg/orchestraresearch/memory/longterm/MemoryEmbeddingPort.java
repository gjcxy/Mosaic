package com.xtfcg.orchestraresearch.memory.longterm;

/** 长期记忆嵌入端口：测试可替换，生产默认委托 EmbeddingService。 */
public interface MemoryEmbeddingPort {

    float[] embed(String text);
}
