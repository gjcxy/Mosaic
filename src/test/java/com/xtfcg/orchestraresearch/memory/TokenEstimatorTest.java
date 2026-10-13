package com.xtfcg.orchestraresearch.memory;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TokenEstimator 单元测试：短记忆预算制的计量基准。
 * 估算规则刻意保守（宁可高估，不要把预算撑爆）：ASCII 每 4 字符 1 token，其余（中文）每字符 1 token。
 */
class TokenEstimatorTest {

    @Test
    void estimateStringCountsChineseByCharAndAsciiByFour() {
        // 4 个汉字 = 4 token；4 个 ASCII 字符 = 1 token
        assertThat(TokenEstimator.estimate("混合检索")).isEqualTo(4);
        assertThat(TokenEstimator.estimate("abcd")).isEqualTo(1);
        // "mixed "（含空格 6 字符）按两段记（4 + 余 2 补 1 = 2 token），中文 2 字各 1 token
        assertThat(TokenEstimator.estimate("mixed 混合")).isEqualTo(2 + 2);
    }

    @Test
    void estimateStringFlushesPartialAsciiRunOnChineseBoundary() {
        // "ab"（不足4字符）后面接中文：不能把这一段的余量吞掉
        assertThat(TokenEstimator.estimate("ab中")).isEqualTo(2);
        assertThat(TokenEstimator.estimate("abcdefg中文")).isEqualTo(2 + 2);
    }

    @Test
    void estimateStringHandlesBlankInput() {
        assertThat(TokenEstimator.estimate((String) null)).isZero();
        assertThat(TokenEstimator.estimate("")).isZero();
    }

    @Test
    void estimateMessageUsesTextLength() {
        Message message = new AssistantMessage("答案答案");
        assertThat(TokenEstimator.estimate(message)).isEqualTo(4);
    }

    @Test
    void estimateMessageWithNullTextIsZero() {
        // getText() 返回 null 的消息（如纯工具调用）不该把估算打断
        Message blank = new UserMessage("");
        assertThat(TokenEstimator.estimate(blank)).isZero();
    }

    @Test
    void estimateListSumsMessages() {
        List<Message> messages = List.of(new UserMessage("问题"), new AssistantMessage("回答"));
        assertThat(TokenEstimator.estimate(messages)).isEqualTo(4);
    }
}
