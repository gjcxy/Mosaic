package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审核输入不应把 CSS/JS 当正文：结构化提取后只保留标题、段落、列表、表格。
 */
class ReviewerNodeInputTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String JUDGE_JSON =
            "{\"relevancy\":0.9,\"correctness\":0.8,\"faithfulness\":0.85,\"feedback\":\"ok\"}";
    private static final String REVIEW_JSON =
            "{\"quality_check\":{\"passed\":true,\"overall_score\":88,\"summary\":\"ok\"}}";
    private static final String HTML = """
            <html><head><style>:root { --bg: #f4f7fb; color: red; }</style></head>
            <body><h1>研究报告</h1><p>正文内容</p></body></html>
            """;

    static class CapturingSession implements MessageSession {
        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }

        @Override
        public void sendMessage(String msg) {
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
        }
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text))))
                .build();
    }

    @Test
    void reviewInputDropsCssAndKeepsHeadingStructure() {
        var planModel = mock(ChatModel.class);
        // 第 1 次调用 = 机器评估 judge（阻塞），第 2 次 = 结构化判定（流式）
        when(planModel.call(any(Prompt.class))).thenReturn(response(JUDGE_JSON));
        when(planModel.stream(any(Prompt.class))).thenReturn(Flux.just(response(REVIEW_JSON)));

        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID)).thenReturn(HTML.getBytes(StandardCharsets.UTF_8));

        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.MACHINE_EVALUATION)).thenReturn("judge-system");
        when(prompts.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK))
                .thenReturn("judge-user {task} {reportContent}");
        when(prompts.getPrompt(Constant.Prompts.QUALITY_REVIEWER)).thenReturn("review-system");
        when(prompts.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK))
                .thenReturn("review-user {task} {reportContent} {machineScores}");

        var reviewer = new ReviewerNode(new CapturingSession());
        ReflectionTestUtils.setField(reviewer, "planChatClient", ChatClient.builder(planModel).build());
        ReflectionTestUtils.setField(reviewer, "promptManagement", prompts);
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);

        reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        var callCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(1)).call(callCaptor.capture());
        var streamCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(1)).stream(streamCaptor.capture());
        for (Prompt prompt : List.of(callCaptor.getValue(), streamCaptor.getValue())) {
            assertThat(prompt.getContents()).doesNotContain("--bg", "color: red")
                    .contains("# 研究报告", "正文内容");
        }
    }
}
