package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 结构化审核 JSON 含逐项检查与返修建议，长报告在 8k 上限下会被截断；
 * 与 Writer/Analyst 对齐到 16384。
 */
class ReviewerNodeMaxTokensTest {

    @Test
    void maxTokensIsWideEnoughForStructuredReview() {
        // maxTokens() 声明在 agent 包的 GenerationBaseAgent 中，
        // node 包的测试不是其子类，需借匿名子类放开 protected 访问
        var reviewer = new ReviewerNode(mock(MessageSession.class)) {
            @Override
            public int maxTokens() {
                return super.maxTokens();
            }
        };

        assertThat(reviewer.maxTokens()).isEqualTo(16384);
    }
}
