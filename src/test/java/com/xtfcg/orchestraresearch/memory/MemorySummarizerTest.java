package com.xtfcg.orchestraresearch.memory;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MemorySummarizer 单元测试：短期记忆压缩调用的三道守卫。
 * 1. 正常返回摘要文本（去除首尾空白）；
 * 2. 摘要没变短（≥ 原文）→ 返回 null，调用方据此保留原消息（防"摘要不降反升"后丢消息）；
 * 3. 模型异常/空输出 → 返回 null，不让记忆写入路径整体失败。
 */
class MemorySummarizerTest {

    private static ChatResponse response(String text) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text))))
                .build();
    }

    /** 组装被测对象：注入 mock 模型客户端与提示词管理（提示词内容用桩文本即可，本次不校验生产提示词） */
    private static MemorySummarizer summarizerWith(ChatModel model) {
        var summarizer = new MemorySummarizer();
        ReflectionTestUtils.setField(summarizer, "chatClient", ChatClient.builder(model).build());
        var promptManagement = mock(PromptManagement.class);
        when(promptManagement.getPrompt(Constant.Prompts.MEMORY_CONSOLIDATION)).thenReturn("压缩提示词");
        ReflectionTestUtils.setField(summarizer, "promptManagement", promptManagement);
        return summarizer;
    }

    @Test
    void returnsTrimmedSummaryOnSuccess() {
        var model = mock(ChatModel.class);
        // 模型摘要必须确实比原文短，压缩才有意义（否则命中"没变短"守卫返回 null）
        when(model.call(any(Prompt.class))).thenReturn(response("  用户先问混合检索，结论是 RRF 融合。  "));
        var summarizer = summarizerWith(model);

        var summary = summarizer.summarize(List.of(
                new UserMessage("用户先问混合检索怎么实现的，"), new AssistantMessage("最后得到 RRF 融合的结论，这里还有很多细节")));

        assertThat(summary).isEqualTo("用户先问混合检索，结论是 RRF 融合。");
        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(captor.capture());
        // 待摘要原文必须完整进入用户消息（保留细节靠的是模型，但原文不能在中途丢）
        assertThat(captor.getValue().getInstructions().toString()).contains("混合检索");
    }

    @Test
    void returnsNullWhenSummaryNotShorterThanSource() {
        var model = mock(ChatModel.class);
        // 摘要与原文等长（28 token，估算是字符级线性计数）：等于没压缩，必须返回 null 让调用方保留原文
        when(model.call(any(Prompt.class)))
                .thenReturn(response("这是一段足够长的摘要内容，用来模拟模型没有压缩成功的情况。"));
        var summarizer = summarizerWith(model);

        var summary = summarizer.summarize(List.of(new UserMessage("原文内容原文内容原文内容原文内容原文内容原文内容原文内容")));

        assertThat(summary).isNull();
    }

    @Test
    void returnsNullOnBlankOutput() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response("   "));
        var summarizer = summarizerWith(model);

        assertThat(summarizer.summarize(List.of(new UserMessage("问题")))).isNull();
    }

    @Test
    void returnsNullWhenModelThrows() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException("model down"));
        var summarizer = summarizerWith(model);

        assertThat(summarizer.summarize(List.of(new UserMessage("问题")))).isNull();
    }

    @Test
    void emptyMessagesDoNotCallModel() {
        var model = mock(ChatModel.class);
        var summarizer = summarizerWith(model);

        assertThat(summarizer.summarize(List.<Message>of())).isNull();
        // 用 verify(never) 针对 call：ChatClient 构建与请求组装本身会读 getDefaultOptions/getDefaultTools，
        // verifyNoInteractions 会把构造期的正常交互一起算进来
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void consolidationPromptKeepsCriticalInstructions() {
        // 生产提示词（classpath:prompts/memory/MemoryConsolidation.txt）必须存在且包含两条硬要求：
        // 关键数字原样保留、压缩到原文三分之一以内（后者与"摘要没变短就丢弃"的守卫互为兜底）
        var prompt = cn.hutool.core.io.resource.ResourceUtil
                .readStr("prompts/memory/MemoryConsolidation.txt", java.nio.charset.StandardCharsets.UTF_8);

        assertThat(prompt).contains("三分之一").contains("原样保留");
    }
}
