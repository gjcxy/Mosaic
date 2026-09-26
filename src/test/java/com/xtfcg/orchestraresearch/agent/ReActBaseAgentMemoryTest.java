package com.xtfcg.orchestraresearch.agent;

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
import static org.mockito.Mockito.when;

/**
 * ReActBaseAgent 对话记忆（用户轮次粒度）单元测试：
 * 历史注入位置（记忆栅栏标记之后）/ 保存内容（用户输入 + 最终结果）/
 * 结果为空仅存用户输入 / 无会话 ID 时整体跳过。
 */
class ReActBaseAgentMemoryTest {

    private ChatMemory chatMemory;
    private MessageSession messageSession;
    private TestReActAgent agent;

    @BeforeEach
    void setUp() {
        chatMemory = mock(ChatMemory.class);
        messageSession = mock(MessageSession.class);
        agent = new TestReActAgent(messageSession);
        ReflectionTestUtils.setField(agent, "chatMemory", chatMemory);
        // 模拟入口 Agent：启用对话记忆（子 Agent 默认关闭，见 ReActBaseAgent 注释）
        agent.setDialogueMemoryEnabled(true);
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
    }
}
