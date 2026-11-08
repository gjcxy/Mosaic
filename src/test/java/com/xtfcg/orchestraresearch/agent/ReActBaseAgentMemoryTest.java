package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.memory.api.context.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.SessionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ReActBaseAgentMemoryTest {

    private TaskMemoryCoordinator coordinator;
    private ContextProperties properties;
    private MessageSession messageSession;
    private TestReActAgent agent;

    @BeforeEach
    void setUp() {
        coordinator = mock(TaskMemoryCoordinator.class);
        properties = new ContextProperties();
        messageSession = mock(MessageSession.class);
        agent = new TestReActAgent(messageSession);
        ReflectionTestUtils.setField(agent, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(agent, "contextProperties", properties);
        agent.setDialogueMemoryEnabled(true);
    }

    private static ContextBundle bundle(String text) {
        return ContextBundle.builder().blocks(List.of(ContextBlock.builder()
                .section(ContextSection.RECENT_TURNS).content(text).build())).build();
    }

    private LinkedList<Message> initialInput() {
        var list = new LinkedList<Message>();
        agent.addInitInput(list, "当前任务");
        return list;
    }

    @Test
    void injectMemoryContextInsertsAfterFence() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("用户: 上一轮问题"));

        var list = initialInput();
        agent.injectMemoryContext(list);

        assertThat(list).hasSize(4);
        assertThat(list.get(2).getText()).isEqualTo(ReActBaseAgent.MEMORY_FENCE_START);
        assertThat(list.get(3)).isInstanceOf(SystemMessage.class);
        assertThat(list.get(3).getText()).contains("上一轮问题");
    }

    @Test
    void injectMemoryContextReplacesPreviousBlock() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        var list = initialInput();
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("旧记忆"));
        agent.injectMemoryContext(list);
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("新记忆"));
        agent.injectMemoryContext(list);

        assertThat(list).hasSize(4);
        assertThat(list.get(3).getText()).contains("新记忆").doesNotContain("旧记忆");
    }

    @Test
    void beginMemoryUsesConversationAndUserId() {
        when(messageSession.getId()).thenReturn("conv-1");
        when(messageSession.getUserId()).thenReturn("user-1");
        var session = MemorySession.builder().conversationId("conv-1").taskId("task-1").build();
        when(coordinator.begin(new SessionStartRequest("conv-1", "user-1", "任务")))
                .thenReturn(session);

        assertThat(agent.beginMemory("任务")).isSameAs(session);
    }

    @Test
    void beginMemorySkipsWhenDisabledOrBlank() {
        agent.setDialogueMemoryEnabled(false);
        assertThat(agent.beginMemory("任务")).isNull();

        agent.setDialogueMemoryEnabled(true);
        when(messageSession.getId()).thenReturn(null);
        assertThat(agent.beginMemory("任务")).isNull();
        verifyNoInteractions(coordinator);
    }

    @Test
    void finishMemoryReportsSuccess() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        ReflectionTestUtils.setField(agent, "finalResult", "最终报告");

        agent.finishMemory();

        var captor = ArgumentCaptor.forClass(TaskOutcome.class);
        verify(coordinator).onTaskFinished(any(), captor.capture());
        assertThat(captor.getValue().getFinalResult()).isEqualTo("最终报告");
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(ReflectionTestUtils.getField(agent, "taskMemorySession")).isNull();
    }

    @Test
    void cancelMemoryReportsReason() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());

        agent.cancelMemory("用户取消");

        verify(coordinator).onTaskCancelled(any(), eq("用户取消"));
        assertThat(ReflectionTestUtils.getField(agent, "taskMemorySession")).isNull();
    }

    @Test
    void nullCoordinatorDoesNotBreak() {
        ReflectionTestUtils.setField(agent, "taskMemoryCoordinator", null);
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());

        var list = initialInput();
        agent.injectMemoryContext(list);
        agent.finishMemory();
        agent.cancelMemory("x");

        assertThat(list).hasSize(3);
    }

    static class TestReActAgent extends ReActBaseAgent {
        TestReActAgent(MessageSession session) {
            super(session);
        }

        @Override
        protected String getCurrentStatus() {
            return "status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
            inputList.add(new SystemMessage("system"));
            inputList.add(new UserMessage(task));
            inputList.add(new UserMessage(MEMORY_FENCE_START));
        }
    }
}
