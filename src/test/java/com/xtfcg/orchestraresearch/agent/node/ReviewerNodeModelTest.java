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
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ReviewerNode 模型分工单元测试（纯单元测试，不启动 Spring 上下文）：
 * 审核的两步（机器评估 judge + 结构化判定）都必须走计划模型（plan-model，强模型），
 * 执行模型（agent-model）不参与审核。
 * <p>
 * 判定的 passed 直接决定是否触发返修——一轮返修 = 一整轮 Writer + Reviewer 的 token 成本，
 * 用弱模型做判定不划算（旧实现：judge 走 plan 模型、判定却走 agent 模型）。
 */
class ReviewerNodeModelTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String JUDGE_JSON =
            "{\"relevancy\":0.9,\"correctness\":0.8,\"faithfulness\":0.85,\"feedback\":\"结构完整\"}";
    private static final String REVIEW_JSON =
            "{\"quality_check\":{\"passed\":true,\"overall_score\":88,\"summary\":\"达到交付标准\"}}";

    /** 捕获型会话：收集所有发送的 DTO */
    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();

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
            sent.add(messageDTO);
        }
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text))))
                .build();
    }

    private static ChatResponse response(String text, String finishReason) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason(finishReason).build())))
                .build();
    }

    @Test
    void bothReviewStepsUsePlanModel() {
        var planModel = mock(ChatModel.class);
        var agentModel = mock(ChatModel.class);
        // 第 1 次调用 = 机器评估 judge，第 2 次 = 结构化判定
        when(planModel.call(any(Prompt.class))).thenReturn(response(JUDGE_JSON), response(REVIEW_JSON));

        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn("<html><body>报告正文</body></html>".getBytes(StandardCharsets.UTF_8));

        var promptManagement = mock(PromptManagement.class);
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION)).thenReturn("judge-system");
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK))
                .thenReturn("judge-user {task} {reportContent}");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER)).thenReturn("review-system");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK))
                .thenReturn("review-user {task} {reportContent} {machineScores}");

        var session = new CapturingSession();
        var reviewer = new ReviewerNode(session);
        // 两个客户端都按项目测试惯例注入（与 GenerationBaseAgentStreamTest 同款）
        ReflectionTestUtils.setField(reviewer, "planChatClient", ChatClient.builder(planModel).build());
        ReflectionTestUtils.setField(reviewer, "chatClient", ChatClient.builder(agentModel).build());
        ReflectionTestUtils.setField(reviewer, "promptManagement", promptManagement);
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);

        var result = reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        // 两步审核都落在强模型上：judge + 判定各一次，且每次都必须显式设输出上限
        // （不设会落到服务端默认 4096，判定 JSON 被截断后 Planner 读不到 quality_check.passed）
        var promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(2)).call(promptCaptor.capture());
        for (Prompt prompt : promptCaptor.getAllValues()) {
            assertThat(prompt.getOptions()).isInstanceOf(DeepSeekChatOptions.class);
            assertThat(((DeepSeekChatOptions) prompt.getOptions()).getMaxTokens()).isNotNull();
        }
        // 执行模型完全不参与审核
        verify(agentModel, never()).call(any(Prompt.class));
        // 返回的是判定结果本身（不是 judge 的机器分）
        assertThat(result).isEqualTo(REVIEW_JSON);
    }

    @Test
    void truncatedReviewJsonFailsInsteadOfReturningPassed() {
        var planModel = mock(ChatModel.class);
        // 第 2 次（结构化判定）被 max_tokens 截断：不能把残缺 JSON 返回给 Planner
        when(planModel.call(any(Prompt.class)))
                .thenReturn(response(JUDGE_JSON), response(REVIEW_JSON, "length"));

        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn("<html><body>报告正文</body></html>".getBytes(StandardCharsets.UTF_8));

        var promptManagement = mock(PromptManagement.class);
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION)).thenReturn("judge-system");
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK))
                .thenReturn("judge-user {task} {reportContent}");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER)).thenReturn("review-system");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK))
                .thenReturn("review-user {task} {reportContent} {machineScores}");

        var reviewer = new ReviewerNode(new CapturingSession());
        ReflectionTestUtils.setField(reviewer, "planChatClient", ChatClient.builder(planModel).build());
        ReflectionTestUtils.setField(reviewer, "promptManagement", promptManagement);
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);

        var result = reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        assertThat(reviewer.isFailed()).isTrue();
        assertThat(result).contains("max_tokens").contains("截断");
    }
}
