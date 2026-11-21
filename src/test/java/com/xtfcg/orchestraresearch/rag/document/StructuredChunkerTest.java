package com.xtfcg.orchestraresearch.rag.document;

import org.junit.jupiter.api.Test;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class StructuredChunkerTest {

    @Test
    void splitsInlineHeadingAndKeepsHeadingPath() {
        var text = "# 文档\n正文一。## 第一节\n内容一。";

        var chunks = StructuredChunker.chunk(text, 800, 100);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).heading()).isEqualTo("# 文档");
        assertThat(chunks.get(0).text()).isEqualTo("# 文档\n正文一。");
        assertThat(chunks.get(1).heading()).isEqualTo("# 文档 > ## 第一节");
        assertThat(chunks.get(1).text()).isEqualTo("## 第一节\n内容一。");
    }

    @Test
    void mergesLeafSiblingsUnderSameParent() {
        var text = "# 文档\n## 第一节\n内容一。\n## 第二节\n内容二。";

        var chunks = StructuredChunker.chunk(text, 800, 100);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).heading()).isEqualTo("# 文档 > ## 第一节");
        assertThat(chunks.get(0).text())
                .isEqualTo("## 第一节\n内容一。\n## 第二节\n内容二。");
    }

    @Test
    void noHeadingDocumentStillChunksWithinLimit() {
        var text = "人工智能技术发展迅速。".repeat(80);

        var chunks = StructuredChunker.chunk(text, 200, 20);

        assertThat(chunks).hasSizeGreaterThan(1);
        chunks.forEach(c -> {
            assertThat(c.text().length()).isLessThanOrEqualTo(200);
            assertThat(c.heading()).isEmpty();
        });
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).index()).isEqualTo(i);
        }
    }

    @Test
    void overlapStartsAtWholeSentence() {
        var sentence = "这是一个完整句子。";
        var text = "## 节\n" + sentence.repeat(30);

        var chunks = StructuredChunker.chunk(text, 200, 20);

        assertThat(chunks.size()).isGreaterThan(1);
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i).text()).startsWith(sentence);
        }
    }

    @Test
    void tableKeepsHeaderWhenSplit() {
        var header = "| 列A | 列B |\n|---|---|";
        var rows = IntStream.rangeClosed(1, 30)
                .mapToObj(i -> "| 行" + i + " | 值" + i + " |")
                .collect(Collectors.joining("\n"));

        var chunks = StructuredChunker.chunk("## 表格\n" + header + "\n" + rows, 120, 0);

        assertThat(chunks.size()).isGreaterThan(1);
        chunks.forEach(c -> {
            assertThat(c.text().length()).isLessThanOrEqualTo(120);
            assertThat(c.text()).contains("| 列A | 列B |").contains("|---|---|");
        });
    }

    @Test
    void fenceContentIsNotParsedAsHeading() {
        var text = "## 配置\n```yaml\n# 注释行\nkey: value\n```\n说明。";

        var chunks = StructuredChunker.chunk(text, 800, 100);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).heading()).isEqualTo("## 配置");
        assertThat(chunks.get(0).text()).contains("# 注释行");
    }

    @Test
    void unclosedFenceFallsBackToStructureParsing() {
        var text = "## 章\n```text\n# 内部标题\n正文。";

        var chunks = StructuredChunker.chunk(text, 800, 100);

        assertThat(chunks).anySatisfy(c -> assertThat(c.heading()).contains("内部标题"));
    }

    @Test
    void orphanFenceMarkerLineIsDropped() {
        var text = "## 章\n```text\n正文。";

        var chunks = StructuredChunker.chunk(text, 800, 100);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).isEqualTo("## 章\n正文。");
    }

    @Test
    void emptyHeadingIsDropped() {
        var text = "###\n## 有效标题\n内容。";

        var chunks = StructuredChunker.chunk(text, 800, 100);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).heading()).isEqualTo("## 有效标题");
        assertThat(chunks.get(0).text()).doesNotContain("###");
    }
}
