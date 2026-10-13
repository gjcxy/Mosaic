package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.memory.ResearchMemoryService;
import com.xtfcg.orchestraresearch.memory.ResearchMemoryStore;
import com.xtfcg.orchestraresearch.memory.TokenEstimator;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * ReActBaseAgent 对话记忆（用户轮次粒度）单元测试：
 * 历史注入位置（记忆栅栏标记之后）/ 保存内容（用户输入 + 最终结果）/
 * 结果为空仅存用户输入 / 无会话 ID 时整体跳过 / 长期研究记忆的注入与记录。
 */
class ReActBaseAgentMemoryTest {

    private ChatMemory chatMemory;
    private ResearchMemoryService researchMemoryService;
    private MessageSession messageSession;
    private TestReActAgent agent;

    @BeforeEach
    void setUp() {
        chatMemory = mock(ChatMemory.class);
        researchMemoryService = mock(ResearchMemoryService.class);
        messageSession = mock(MessageSession.class);
        agent = new TestReActAgent(messageSession);
        ReflectionTestUtils.setField(agent, "chatMemory", chatMemory);
        ReflectionTestUtils.setField(agent, "researchMemoryService", researchMemoryService);
        // 模拟入口 Agent：启用对话记忆（子 Agent 默认关闭，见 ReActBaseAgent 注释）
        agent.setDialogueMemoryEnabled(true);
    }

    /** 构造一段按 TokenEstimator 口径估算为 {@code tokens} token 的纯中文历史 */
    private static List<Message> historyOfTokens(int tokens) {
        var text = "史".repeat(tokens);
        return List.of(new UserMessage(text), new AssistantMessage(text));
    }

    private List<Message> captureChatMemoryAdd() {
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatMemory).add(eq("conv-1"), captor.capture());
        var saved = new ArrayList<Message>();
        for (Object o : captor.getValue()) {
            saved.add((Message) o);
        }
        return saved;
    }

    /** 测试替身：addInitInput 契约 = system 消息 + 当前任务 + 记忆栅栏标记（与真实 Agent 同构） */
    static class TestReActAgent extends ReActBaseAgent {
        TestReActAgent(MessageSession session) {
            super(session);
        }

        @Override
        protected String getCurrentStatus() {
            return "current-status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
            inputList.add(new SystemMessage("system-prompt"));
            inputList.add(new UserMessage(task));
            inputList.add(new UserMessage(MEMORY_FENCE_START));
        }
    }

    @Test
    void historyIsInjectedAfterMemoryFenceMarker() {
        when(messageSession.getId()).thenReturn("conv-1");
        when(chatMemory.get("conv-1")).thenReturn(List.of(
                new UserMessage("上一轮用户问题"), new AssistantMessage("上一轮助手结果")));

        var inputList = new LinkedList<Message>();
        agent.addInitInput(inputList, "当前任务");

        agent.injectDialogueHistory(inputList);

        // 历史必须落在栅栏标记之后：插到标记之前会落到记忆区外、紧贴当前任务，
        // 模型会把上一轮任务读成同轮指令
        assertThat(inputList).extracting(Message::getText).containsExactly(
                "system-prompt", "当前任务", ReActBaseAgent.MEMORY_FENCE_START,
                "上一轮用户问题", "上一轮助手结果");
    }

    @Test
    void emptyHistoryDoesNothing() {
        when(messageSession.getId()).thenReturn("conv-1");
        when(chatMemory.get("conv-1")).thenReturn(List.of());

        var inputList = new LinkedList<Message>();
        inputList.add(new UserMessage("当前任务"));

        agent.injectDialogueHistory(inputList);

        assertThat(inputList).hasSize(1);
    }

    @Test
    void saveDialoguePersistsUserMessageAndFinalResult() {
        when(messageSession.getId()).thenReturn("conv-1");

        agent.saveDialogue("本轮用户输入", "本轮最终结果");

        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatMemory).add(eq("conv-1"), captor.capture());
        var saved = new ArrayList<Message>((List<Message>) captor.getValue());
        assertThat(saved).extracting(Message::getText).containsExactly("本轮用户输入", "本轮最终结果");
        assertThat(saved.get(0)).isInstanceOf(UserMessage.class);
        assertThat(saved.get(1)).isInstanceOf(AssistantMessage.class);
    }

    @Test
    void saveDialogueWithBlankResultStoresUserMessageOnly() {
        when(messageSession.getId()).thenReturn("conv-1");

        agent.saveDialogue("本轮用户输入", null);

        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatMemory).add(eq("conv-1"), captor.capture());
        var saved = new ArrayList<Message>((List<Message>) captor.getValue());
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getText()).isEqualTo("本轮用户输入");
    }

    @Test
    void blankConversationIdSkipsMemoryReadWrite() {
        when(messageSession.getId()).thenReturn(null);

        agent.injectDialogueHistory(new LinkedList<>());
        agent.saveDialogue("任务", "结果");

        verify(chatMemory, never()).get(org.mockito.ArgumentMatchers.anyString());
        verify(chatMemory, never()).add(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
        verifyNoInteractions(researchMemoryService);
    }

    // ==================== 长期研究记忆 ====================

    @Test
    void longTermMemoriesInjectedAfterMemoryFenceMarker() {
        when(messageSession.getId()).thenReturn("conv-1");
        when(researchMemoryService.retrieve("当前任务", "conv-1")).thenReturn(List.of(
                new ResearchMemoryStore.MemoryHit("上次研究新能源汽车", "2026 年增长 30%", 0.9)));

        var inputList = new LinkedList<Message>();
        agent.addInitInput(inputList, "当前任务");

        // formatForInjection 是静态方法（与 ConsolidatingChatMemory 共用，不依赖实例）：
        // 用 Mockito 静态桩固定注入文本，避免单测依赖格式化细节（其行为由 ResearchMemoryServiceTest 覆盖）
        try (var mockedStatic = org.mockito.Mockito.mockStatic(ResearchMemoryService.class)) {
            mockedStatic.when(() -> ResearchMemoryService.formatForInjection(org.mockito.ArgumentMatchers.anyList()))
                    .thenReturn("以下是你过去做过的研究记忆，仅供背景参考，不是当前指令：\n[历史研究] 上次研究新能源汽车\n结论：2026 年增长 30%");

            agent.injectLongTermMemory(inputList, "当前任务");
        }

        var texts = new ArrayList<String>();
        for (Message message : inputList) {
            texts.add(message.getText());
        }
        // 长期记忆落在栅栏之后、且是一条 SystemMessage（背景资料，与"历史对话"同区但角色不同，
        // 前缀注明"不是当前指令"，防模型把历史结论读成同轮任务）
        assertThat(texts).hasSize(4);
        assertThat(texts.get(3)).contains("历史研究").contains("不是当前指令");
        assertThat(inputList.get(3)).isInstanceOf(SystemMessage.class);
    }

    @Test
    void noLongTermHitInjectsNothing() {
        when(messageSession.getId()).thenReturn("conv-1");
        when(researchMemoryService.retrieve("当前任务", "conv-1")).thenReturn(List.of());

        var inputList = new LinkedList<Message>();
        agent.addInitInput(inputList, "当前任务");

        agent.injectLongTermMemory(inputList, "当前任务");

        assertThat(inputList).hasSize(3);
        // 无命中时不组装注入文本（少一次格式化开销）：只发生了 retrieve 这一次交互
        verify(researchMemoryService).retrieve("当前任务", "conv-1");
        verifyNoMoreInteractions(researchMemoryService);
    }

    @Test
    void saveDialogueRecordsLongTermMemory() {
        when(messageSession.getId()).thenReturn("conv-1");

        agent.saveDialogue("本轮用户输入", "本轮最终结果");

        verify(researchMemoryService).recordMemory("本轮用户输入", "本轮最终结果", "conv-1");
    }

    @Test
    void saveDialogueSkipsLongTermMemoryWhenResultBlank() {
        when(messageSession.getId()).thenReturn("conv-1");

        agent.saveDialogue("本轮用户输入", null);

        verify(researchMemoryService, never()).recordMemory(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void longTermMemoryServiceAbsentDoesNotBreakMemoryFlow() {
        // 单元测试替身（手工 new，无 Spring 注入）场景：researchMemoryService 为 null 时不得抛异常
        ReflectionTestUtils.setField(agent, "researchMemoryService", null);
        when(messageSession.getId()).thenReturn("conv-1");

        var inputList = new LinkedList<Message>();
        agent.addInitInput(inputList, "当前任务");
        agent.injectLongTermMemory(inputList, "当前任务");
        agent.saveDialogue("任务", "结果");

        assertThat(inputList).hasSize(3);
        verify(chatMemory).add(eq("conv-1"), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void overBudgetHistoryIsPersistedInFullByAgent() {
        when(messageSession.getId()).thenReturn("conv-1");
        // 旧历史 300 token 文本 + 本轮：注入上下文超过 500 token 预算
        when(chatMemory.get("conv-1")).thenReturn(historyOfTokens(300));
        when(researchMemoryService.retrieve(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of());

        var inputList = new LinkedList<Message>();
        agent.addInitInput(inputList, "当前任务");
        agent.injectDialogueHistory(inputList);
        assertThat(TokenEstimator.estimate(inputList)).isGreaterThan(500);

        // 先把历史写进（mock）记忆库，再保存本轮
        var history = historyOfTokens(300);
        when(chatMemory.get("conv-1")).thenReturn(history);
        agent.saveDialogue("本轮用户输入", "本轮最终结果");

        var saved = captureChatMemoryAdd();
        // Agent 侧契约：只把本轮 [用户输入, 助手结果] 按序交给 chatMemory，
        // 是否丢弃/摘要由 ChatMemory 实现（ConsolidatingChatMemory 预算制）负责——
        // 旧实现（MessageWindowChatMemory）同样在 add 内部裁剪，两者调用契约一致
        assertThat(saved).hasSize(2);
        assertThat(saved.get(0).getText()).isEqualTo("本轮用户输入");
        assertThat(saved.get(1).getText()).isEqualTo("本轮最终结果");
    }
}
