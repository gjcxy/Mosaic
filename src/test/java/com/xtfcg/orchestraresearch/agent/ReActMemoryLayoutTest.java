package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.memory.api.context.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 记忆块位置优化：放在历史之后、当前状态之前，保持 system+task+历史 的稳定前缀；
 * 记忆未变化时不移动/不重复，内容变化时才移除旧块并插入状态前。
 */
class ReActMemoryLayoutTest {

    private TaskMemoryCoordinator coordinator;
    private TestReActAgent agent;

    @BeforeEach
    void setUp() {
        coordinator = mock(TaskMemoryCoordinator.class);
        agent = new TestReActAgent(mock(MessageSession.class));
        ReflectionTestUtils.setField(agent, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(agent, "contextProperties", new ContextProperties());
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        agent.setDialogueMemoryEnabled(true);
    }

    private static ContextBundle bundle(String text) {
        return ContextBundle.builder().blocks(List.of(ContextBlock.builder()
                .section(ContextSection.RECENT_TURNS).content(text).build())).build();
    }

    private LinkedList<Message> initialInput() {
        var list = new LinkedList<Message>();
        list.add(new SystemMessage("system"));
        list.add(new UserMessage("task"));
        list.add(new UserMessage(ReActBaseAgent.MEMORY_FENCE_START));
        return list;
    }

    @Test
    void memoryIsInsertedBeforeTrailingStatusAfterHistory() {
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("历史记忆"));
        var list = initialInput();
        list.add(new UserMessage("历史观察"));
        list.add(new UserMessage("当前状态"));

        agent.injectMemoryContext(list, true);

        assertThat(list).hasSize(6);
        assertThat(list.get(3).getText()).isEqualTo("历史观察");
        assertThat(list.get(4)).isInstanceOf(SystemMessage.class);
        assertThat(list.get(4).getText()).contains("历史记忆");
        assertThat(list.get(5).getText()).isEqualTo("当前状态");
    }

    @Test
    void changedMemoryReplacesOldBlockBeforeTrailingStatus() {
        var list = initialInput();
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("旧记忆"));
        agent.injectMemoryContext(list);
        list.add(new UserMessage("历史观察"));
        list.add(new UserMessage("当前状态"));
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("新记忆"));

        agent.injectMemoryContext(list, true);

        assertThat(list).hasSize(6);
        assertThat(list.get(3).getText()).isEqualTo("历史观察");
        assertThat(list.get(4)).isInstanceOf(SystemMessage.class);
        assertThat(list.get(4).getText()).contains("新记忆").doesNotContain("旧记忆");
        assertThat(list.get(5).getText()).isEqualTo("当前状态");
    }

    @Test
    void unchangedMemoryStaysInPlaceWithoutDuplication() {
        var list = initialInput();
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("稳定记忆"));
        agent.injectMemoryContext(list);
        var memory = list.get(3);
        list.add(new UserMessage("历史观察"));
        list.add(new UserMessage("当前状态"));

        agent.injectMemoryContext(list, true);

        assertThat(list).hasSize(6);
        assertThat(list.get(3)).isSameAs(memory);
        assertThat(list.get(4).getText()).isEqualTo("历史观察");
        assertThat(list.get(5).getText()).isEqualTo("当前状态");
    }

    @Test
    void blankMemoryRemovesPreviousBlockAndKeepsStatusLast() {
        var list = initialInput();
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("旧记忆"));
        agent.injectMemoryContext(list);
        list.add(new UserMessage("历史观察"));
        list.add(new UserMessage("当前状态"));
        when(coordinator.assemble(any(), eq(6000)))
                .thenReturn(ContextBundle.builder().blocks(List.of()).build());

        agent.injectMemoryContext(list, true);

        assertThat(list).hasSize(5);
        assertThat(list.stream().map(Message::getText)).doesNotContain("旧记忆");
        assertThat(list.get(4).getText()).isEqualTo("当前状态");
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
