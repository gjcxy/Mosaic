package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.agent.node.PlannerNode;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Planner 任务终态：done.success 必须决定记忆晋升使用的 TaskStatus；
 * 未调用 done（如 maxStep 耗尽）按失败收尾，不能默认 SUCCEEDED。
 */
class PlannerTaskStatusTest {

    private PlannerNode planner(TaskMemoryCoordinator coordinator) {
        var planner = new PlannerNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(planner, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(planner, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        return planner;
    }

    private void invokeDone(PlannerNode planner, boolean success, String text) throws Exception {
        Method done = PlannerNode.class.getDeclaredMethod("done", Map.class);
        done.setAccessible(true);
        done.invoke(planner, Map.of("success", success, "text", text));
    }

    @Test
    void doneSuccessFalseReportsFailed() throws Exception {
        var coordinator = mock(TaskMemoryCoordinator.class);
        var planner = planner(coordinator);
        invokeDone(planner, false, "未能完成全部子任务");

        ((ReActBaseAgent) planner).finishMemory();

        var captor = ArgumentCaptor.forClass(TaskOutcome.class);
        verify(coordinator).onTaskFinished(any(), captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.FAILED);
    }

    @Test
    void doneSuccessTrueReportsSucceeded() throws Exception {
        var coordinator = mock(TaskMemoryCoordinator.class);
        var planner = planner(coordinator);
        invokeDone(planner, true, "任务完成");

        ((ReActBaseAgent) planner).finishMemory();

        var captor = ArgumentCaptor.forClass(TaskOutcome.class);
        verify(coordinator).onTaskFinished(any(), captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
    }

    @Test
    void noDoneReportsFailed() {
        var coordinator = mock(TaskMemoryCoordinator.class);
        var planner = planner(coordinator);

        ((ReActBaseAgent) planner).finishMemory();

        var captor = ArgumentCaptor.forClass(TaskOutcome.class);
        verify(coordinator).onTaskFinished(any(), captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.FAILED);
    }
}
