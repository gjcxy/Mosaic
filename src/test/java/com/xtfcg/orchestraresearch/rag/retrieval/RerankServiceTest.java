package com.xtfcg.orchestraresearch.rag.retrieval;

import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RerankService：开关判定、DashScope 响应解析与异常回退边界。
 */
class RerankServiceTest {

    private static final String VALID = """
            {"output":{"results":[
              {"index":2,"relevance_score":0.5},
              {"index":0,"relevance_score":0.9},
              {"index":1,"relevance_score":0.5}
            ]}}
            """;

    @Test
    void parseSortsByScoreDescendingAndTiesByIndex() {
        assertThat(RerankService.parseResults(VALID, 3)).containsExactly(0, 1, 2);
    }

    @Test
    void parseRejectsMissingResults() {
        assertThatThrownBy(() -> RerankService.parseResults("{\"output\":{}}", 3))
                .isInstanceOf(RerankException.class);
    }

    @Test
    void parseRejectsOutOfRangeIndex() {
        var body = "{\"output\":{\"results\":[{\"index\":3,\"relevance_score\":0.9}]}}";
        assertThatThrownBy(() -> RerankService.parseResults(body, 3))
                .isInstanceOf(RerankException.class);
    }

    @Test
    void parseRejectsMalformedJson() {
        assertThatThrownBy(() -> RerankService.parseResults("not-json", 3))
                .isInstanceOf(RerankException.class);
    }

    @Test
    void enabledRequiresSwitchAndApiKey() {
        var properties = new RagProperties();
        var service = new RerankService(properties);

        assertThat(service.isEnabled()).isFalse();
        properties.getHybrid().getRerank().setEnabled(true);
        assertThat(service.isEnabled()).isFalse();
        properties.getHybrid().getRerank().setApiKey("test-key");
        assertThat(service.isEnabled()).isTrue();
    }
}
