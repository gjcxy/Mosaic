package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.agent.node.AnalystNode;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 生成类 Agent 截断检测：finishReason=length 时不得把残缺文本当成完整结果返回。
 */
class GenerationBaseAgentTruncationTest {

    static class TestAgent extends GenerationBaseAgent {
        TestAgent(MessageSession session) {
            super(session);
        }

        @Override
        protected String systemPrompt(String task) {
            return "system";
        }

        @Override
        protected String userPrompt(String task) {
            return "user";
        }
    }

    private static ChatResponse response(String text, String finishReason) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason(finishReason).build())))
                .build();
    }

    private static GenerationBaseAgent agent(ChatModel chatModel, boolean stream) {
        var agent = new TestAgent(mock(MessageSession.class));
        ReflectionTestUtils.setField(agent, "chatClient", ChatClient.builder(chatModel).build());
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(stream);
        ReflectionTestUtils.setField(agent, "modelConfig", cfg);
        return agent;
    }

    @Test
    void nonStreamingFinishReasonLengthThrows() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(response("残缺内容", "length"));

        var agent = agent(chatModel, false);

        assertThatThrownBy(() -> agent.solve("任务"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void streamingFinishReasonLengthThrows() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                response("第一段", "stop"),
                response("第二段", "length")));

        var agent = agent(chatModel, true);

        assertThatThrownBy(() -> agent.solve("任务"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void analystTruncatedOutputReturnsPartialWithMarker() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(response("部分分析", "length"));

        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.DATA_ANALYST_SYSTEM)).thenReturn("system");
        when(prompts.getPrompt(Constant.Prompts.DATA_ANALYST_USER_TASK)).thenReturn("user {task}");

        var analyst = new AnalystNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(analyst, "chatClient", ChatClient.builder(chatModel).build());
        ReflectionTestUtils.setField(analyst, "promptManagement", prompts);
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(false);
        ReflectionTestUtils.setField(analyst, "modelConfig", cfg);

        var result = analyst.solve("任务");

        assertThat(result).contains("部分分析").contains("分析未完成");
    }
}
