package com.xtfcg.orchestraresearch.rag.retrieval;

import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QueryRewriteService：改写结果解析、去重/上限与各类回退边界。
 */
class QueryRewriteServiceTest {

    @Test
    void buildQueriesKeepsOriginalFirstAndAddsRewrites() {
        assertThat(QueryRewriteService.buildQueries("原问题", "[\"改写1\",\"改写2\"]", 3))
                .containsExactly("原问题", "改写1", "改写2");
    }

    @Test
    void buildQueriesStripsCodeFence() {
        var content = "```json\n[\"改写1\",\"改写2\"]\n```";
        assertThat(QueryRewriteService.buildQueries("原问题", content, 3))
                .containsExactly("原问题", "改写1", "改写2");
    }

    @Test
    void buildQueriesFallsBackToOriginalOnInvalidJson() {
        assertThat(QueryRewriteService.buildQueries("原问题", "not-json", 3))
                .containsExactly("原问题");
    }

    @Test
    void buildQueriesDedupesOriginalAndRewrites() {
        assertThat(QueryRewriteService.buildQueries("原问题", "[\"原问题\",\"改写1\",\"改写1\"]", 3))
                .containsExactly("原问题", "改写1");
    }

    @Test
    void buildQueriesCapsTotalSize() {
        assertThat(QueryRewriteService.buildQueries("原问题", "[\"改写1\",\"改写2\",\"改写3\"]", 2))
                .containsExactly("原问题", "改写1");
    }

    @Test
    void buildQueriesHandlesEmptyOrMalformedArray() {
        assertThat(QueryRewriteService.buildQueries("原问题", "[]", 3)).containsExactly("原问题");
        assertThat(QueryRewriteService.buildQueries("原问题", null, 3)).containsExactly("原问题");
    }

    @Test
    void enabledRequiresSwitchAndApiKey() {
        var properties = new RagProperties();
        var service = new QueryRewriteService(properties);

        assertThat(service.isEnabled()).isFalse();
        properties.getRewrite().setEnabled(true);
        assertThat(service.isEnabled()).isFalse();
        properties.getRewrite().setApiKey("test-key");
        assertThat(service.isEnabled()).isTrue();
    }
}
