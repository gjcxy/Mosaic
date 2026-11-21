package com.xtfcg.orchestraresearch.rag.document;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.SourceType;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TextChunker 单元测试：句切分、chunkSize 边界、overlap 回退、空输入、超长文本硬切
 */
class TextChunkerTest {

    private final TextChunker chunker = new TextChunker(new RagProperties());

    @Test
    void blankTextReturnsEmpty() {
        assertThat(chunker.chunk(null)).isEmpty();
        assertThat(chunker.chunk("")).isEmpty();
        assertThat(chunker.chunk("   \n  ")).isEmpty();
    }

    @Test
    void shortTextProducesSingleChunk() {
        var chunks = chunker.chunk("这是一个短文档。只有一句话。");
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).index()).isZero();
        assertThat(chunks.get(0).text()).contains("这是一个短文档");
    }

    @Test
    void longTextSplitsIntoSizedChunks() {
        var text = "人工智能技术发展迅速。".repeat(80);
        var chunks = chunker.chunk(text, 200, 50);
        assertThat(chunks).hasSizeGreaterThan(1);
        chunks.forEach(c -> assertThat(c.text().length()).isLessThanOrEqualTo(200));
        // 相邻块拼接后应覆盖原文（除 overlap 外），index 连续递增
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).index()).isEqualTo(i);
        }
        var joined = String.join("", chunks.stream().map(TextChunker.TextChunk::text).toList());
        assertThat(joined).contains("人工智能技术发展迅速");
    }

    @Test
    void overlapKeepsTailOfPreviousChunk() {
        var text = "句子一，内容比较长。".repeat(20);
        var chunks = chunker.chunk(text, 100, 20);
        assertThat(chunks).hasSizeGreaterThan(1);
        var first = chunks.get(0).text();
        var second = chunks.get(1).text();
        // 第二块开头应包含第一块尾部 overlap 字符
        assertThat(second).startsWith(first.substring(first.length() - 20));
    }

    @Test
    void overlengthContinuousTextIsHardSplit() {
        // 无句末标点的超长连续文本（如代码块）
        var text = "A".repeat(2500);
        var chunks = chunker.chunk(text, 800, 100);
        assertThat(chunks).hasSize(4);
        chunks.forEach(c -> assertThat(c.text().length()).isLessThanOrEqualTo(800));
    }

    @Test
    void singleSentenceExactlyChunkSizeFits() {
        var text = "甲".repeat(100);
        var chunks = chunker.chunk(text, 100, 10);
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).hasSize(100);
    }

    @Test
    void nonPositiveChunkSizeRejected() {
        // chunkSize=0 会让硬切循环步长恒为 0 而死循环，必须在入口拦住
        assertThatThrownBy(() -> chunker.chunk("一些文本", 0, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("chunkSize");
        assertThatThrownBy(() -> chunker.chunk("一些文本", -1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void legacyChunksCarryBlankHeading() {
        var chunks = chunker.chunk("这是一个短文档。只有一句话。");
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).heading()).isEmpty();
    }

    @Test
    void structuredSwitchOffKeepsLegacyChunking() {
        var properties = new RagProperties();
        var chunker = new TextChunker(properties);
        var text = "# 文档\n正文一。## 第一节\n内容一。";

        var chunks = chunker.chunk(text);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).contains("正文一。## 第一节");
        assertThat(chunks.get(0).heading()).isEmpty();
    }

    @Test
    void structuredSwitchOnSplitsAtHeading() {
        var properties = new RagProperties();
        properties.getChunking().setStructuredEnabled(true);
        var chunker = new TextChunker(properties);
        var text = "# 文档\n正文一。## 第一节\n内容一。";

        var chunks = chunker.chunk(text);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).heading()).isEqualTo("# 文档");
        assertThat(chunks.get(1).heading()).isEqualTo("# 文档 > ## 第一节");
    }

    private List<TextChunker.TextChunk> chunk(String text, int chunkSize, int overlap) {
        return chunker.chunk(text, chunkSize, overlap);
    }
}
