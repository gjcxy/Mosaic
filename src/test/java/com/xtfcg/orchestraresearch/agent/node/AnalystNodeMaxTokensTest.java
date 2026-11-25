package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 分析输出含结论/证据表/矩阵/建议，8k 上限实测会被截断；
 * 与 Writer 对齐到 16384。
 */
class AnalystNodeMaxTokensTest {

    @Test
    void maxTokensIsWideEnoughForAnalysis() {
        // maxTokens() 声明在 agent 包的 GenerationBaseAgent 中，
        // node 包的测试不是其子类，需借匿名子类放开 protected 访问
        var analyst = new AnalystNode(mock(MessageSession.class)) {
            @Override
            public int maxTokens() {
                return super.maxTokens();
            }
        };

        assertThat(analyst.maxTokens()).isEqualTo(16384);
    }
}
