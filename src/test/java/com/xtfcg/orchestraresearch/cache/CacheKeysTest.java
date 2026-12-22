package com.xtfcg.orchestraresearch.cache;

import com.xtfcg.orchestraresearch.rag.SearchFilter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 缓存 Key 构造：规范化稳定、字段隔离、不含原始 query 文本。
 */
class CacheKeysTest {

    private final CacheProperties properties = new CacheProperties();
    private final CacheKeys keys = new CacheKeys(properties);

    @Test
    void ragKeyIsStableAndDoesNotLeakQuery() {
        var query = "  2026 年  AI\u00a0趋势  ";
        var first = keys.rag(query, 5, new SearchFilter("ai_industry", "report"), "cfg-hash", 7);
        var second = keys.rag("2026 年 ai 趋势", 5, new SearchFilter("ai_industry", "report"), "cfg-hash", 7);

        assertThat(first).matches("^CACHE:RAG:v1:[0-9a-f]{32}$");
        assertThat(first).isEqualTo(second);
        assertThat(first).doesNotContain("2026").doesNotContain("AI").doesNotContain("ai");
    }

    @Test
    void ragKeyVariesByTopKFilterFingerprintAndVersion() {
        var base = keys.rag("q", 5, new SearchFilter("ai_industry", ""), "cfg", 1);

        assertThat(keys.rag("q", 3, new SearchFilter("ai_industry", ""), "cfg", 1)).isNotEqualTo(base);
        assertThat(keys.rag("q", 5, new SearchFilter("other", ""), "cfg", 1)).isNotEqualTo(base);
        assertThat(keys.rag("q", 5, new SearchFilter("ai_industry", ""), "cfg2", 1)).isNotEqualTo(base);
        assertThat(keys.rag("q", 5, new SearchFilter("ai_industry", ""), "cfg", 2)).isNotEqualTo(base);
        assertThat(keys.rag("q", 5, null, "cfg", 1))
                .isEqualTo(keys.rag("q", 5, SearchFilter.none(), "cfg", 1));
    }

    @Test
    void embeddingAndSearchAndRewriteKeysUseDistinctPrefixes() {
        var emb = keys.embedding(" 文本 A ", "qwen-embed", 1024);
        var search = keys.search(List.of("a", "b c"), 5, 500);
        var rewrite = keys.rewrite("用户问题", "qwen-flash", 3);

        assertThat(emb).matches("^CACHE:EMB:v1:[0-9a-f]{32}$");
        assertThat(search).matches("^CACHE:SEARCH:v1:[0-9a-f]{32}$");
        assertThat(rewrite).matches("^CACHE:REWRITE:v1:[0-9a-f]{32}$");
        assertThat(keys.embedding("文本 a", "qwen-embed", 1024)).isEqualTo(emb);
        assertThat(keys.embedding("文本 a", "other-model", 1024)).isNotEqualTo(emb);
        assertThat(keys.embedding("文本 a", "qwen-embed", 768)).isNotEqualTo(emb);
        assertThat(keys.search(List.of("a", "b c"), 5, 500)).isEqualTo(search);
        assertThat(keys.search(List.of("a", "b c"), 5, 600)).isNotEqualTo(search);
    }

    @Test
    void kbVersionKeyAndCustomPrefix() {
        assertThat(keys.kbVersionKey()).isEqualTo("CACHE:KB:VERSION");
        properties.setKeyPrefix("TEST");
        assertThat(keys.search(List.of("q"), 3, 100)).startsWith("TEST:SEARCH:v1:");
        assertThat(keys.kbVersionKey()).isEqualTo("TEST:KB:VERSION");
    }
}
