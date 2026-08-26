package com.xtfcg.orchestraresearch.rag.embedding;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.SourceType;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EmbeddingService 响应解析单元测试：正常 JSON、index 乱序、维度不符、缺字段、非 JSON
 */
class EmbeddingServiceTest {

    @Test
    void parsesEmbeddingsInIndexOrder() {
        var body = """
                {"data":[
                  {"index":1,"embedding":[0.4,0.5,0.6]},
                  {"index":0,"embedding":[0.1,0.2,0.3]}
                ]}""";
        var vectors = EmbeddingService.parseEmbeddings(body, 3);
        assertThat(vectors).hasSize(2);
        // 按 index 排序：第 0 个是 index=0 的向量
        assertThat(vectors.get(0)).containsExactly(0.1f, 0.2f, 0.3f);
        assertThat(vectors.get(1)).containsExactly(0.4f, 0.5f, 0.6f);
    }

    @Test
    void dimensionMismatchThrows() {
        var body = """
                {"data":[{"index":0,"embedding":[0.1,0.2]}]}""";
        assertThatThrownBy(() -> EmbeddingService.parseEmbeddings(body, 1024))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("维度不符");
    }

    @Test
    void missingDataFieldThrows() {
        assertThatThrownBy(() -> EmbeddingService.parseEmbeddings("{\"usage\":{}}", 1024))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("data");
    }

    @Test
    void emptyDataThrows() {
        assertThatThrownBy(() -> EmbeddingService.parseEmbeddings("{\"data\":[]}", 1024))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("data");
    }

    @Test
    void nonJsonBodyThrows() {
        // hutool 解析 XML 状文本较宽容（XML 转 JSON），随后因缺少 data 字段抛 EmbeddingException
        assertThatThrownBy(() -> EmbeddingService.parseEmbeddings("<html>error</html>", 1024))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("data");
    }

    @Test
    void elementMissingEmbeddingThrows() {
        var body = """
                {"data":[{"index":0}]}""";
        assertThatThrownBy(() -> EmbeddingService.parseEmbeddings(body, 1024))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("embedding");
    }
}
