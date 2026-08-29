package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * GenerationBaseAgent 流式分支单元测试：
 * mock ChatModel 的 stream() 返回分片 Flux，验证增量文本按序推送（type=stream）、
 * streamId 一致、累加全文正确；stream=false 时回退 .call() 且不推送 stream 消息。
 */
class GenerationBaseAgentStreamTest {

    /** 捕获型会话：收集所有发送的 DTO */
    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();
        TestGenerationAgent agent;

        @Override
        public String getId() {
            return "test-session";
        }

        @Override
        public void sendMessage(String msg) {
            sent.add(DialogMessageDTO.builder().type(DialogMessageDTO.TYPE_SERVER).text(msg).build());
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
            sent.add(messageDTO);
        }

        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }
    }

    /** 测试替身：纯生成 Agent，system/user 提示词为固定文本 */
    static class TestGenerationAgent extends GenerationBaseAgent {
        TestGenerationAgent(MessageSession session) {
            super(session);
        }

        @Override
        protected String systemPrompt(String task) {
            return "system:" + task;
        }

        @Override
        protected String userPrompt(String task) {
            return "user:" + task;
        }
    }

    private static ChatResponse chunk(String text) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text))))
                .build();
    }

    private void buildAgent(ChatModel chatModel, boolean stream, CapturingSession session) {
        var agent = new TestGenerationAgent(session);
        session.agent = agent;
        ReflectionTestUtils.setField(agent, "chatClient", ChatClient.builder(chatModel).build());
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(stream);
        ReflectionTestUtils.setField(agent, "modelConfig", cfg);
    }

    @Test
    void streamingPushesChunksInOrderWithSameStreamId() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.fromIterable(List.of(
                chunk("第一章 "), chunk("概述。"), chunk(" 第二章"))));
        var session = new CapturingSession();
        buildAgent(chatModel, true, session);

        var result = session.agent.solve("测试任务");

        assertThat(result).isEqualTo("第一章 概述。 第二章");
        var streams = session.sent.stream()
                .filter(dto -> DialogMessageDTO.TYPE_STREAM.equals(dto.getType()))
                .toList();
        // 测试中 flush-chars 未注入（默认 0），每个非空 delta 推送一条
        assertThat(streams).extracting(DialogMessageDTO::getText).containsExactly("第一章 ", "概述。", " 第二章");
        assertThat(streams).allSatisfy(dto -> {
            assertThat(dto.getAgent()).isEqualTo("TestGenerationAgent");
            assertThat(dto.getStreamId()).isEqualTo(streams.get(0).getStreamId());
        });
        // 流式路径不触发 call()
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void nonStreamingFallsBackToCallWithoutStreamMessages() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chunk("一次性完整结果"));
        var session = new CapturingSession();
        buildAgent(chatModel, false, session);

        var result = session.agent.solve("测试任务");
        assertThat(result).isEqualTo("一次性完整结果");
        verify(chatModel).call(any(Prompt.class));
        verify(chatModel, never()).stream(any(Prompt.class));
        assertThat(session.sent).isEmpty();
    }
}
