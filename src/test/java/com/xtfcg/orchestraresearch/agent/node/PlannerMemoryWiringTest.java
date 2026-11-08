package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PlannerMemoryWiringTest {

    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();

        @Override
        public String getId() {
            return "conv-1";
        }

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

    static class TestPlanner extends PlannerNode {
        TestPlanner(MessageSession session) {
            super(session);
        }

        @Override
        protected void executeNode(SubTaskNode node) {
            node.setResult("result-of-" + node.getSubTask());
            node.setStatus(PlanItemStatus.DONE);
        }
    }

    private TaskMemoryCoordinator coordinator;
    private MemorySession memorySession;
    private TestPlanner planner;

    @BeforeEach
    void setUp() {
        coordinator = mock(TaskMemoryCoordinator.class);
        memorySession = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1")
                .activePartitions(new ArrayList<>()).build();
        planner = new TestPlanner(new CapturingSession());
        ReflectionTestUtils.setField(planner, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(planner, "taskMemorySession", memorySession);
        ReflectionTestUtils.setField(planner, "parallelEnabled", true);
        ReflectionTestUtils.setField(planner, "maxBatch", 3);
    }

    @Test
    void generateNextStartsWorkingPartition() {
        planner.generateNext("researcherAgent", "采集", 4, "g1");

        verify(coordinator).onStepStarted(eq(memorySession),
                eq(new PartitionStartRequest("g1#0", "g1", 0, 1, "researcherAgent", "采集")));
    }

    @Test
    void completedBatchWritesPlanAndToolResult() {
        planner.generateNext("researcherAgent", "采集", 4, "g1");
        planner.executePendingSubTasks();

        var captor = ArgumentCaptor.forClass(PartitionWrite.class);
        verify(coordinator, times(2)).onStepCompleted(eq(memorySession), captor.capture());
        var writes = captor.getAllValues();
        assertThat(writes).hasSize(2);
        assertThat(writes.get(0).getSeq()).isEqualTo(2);
        assertThat(writes.get(0).getPartial().getPlanUpsert().get(0).getStatus())
                .isEqualTo(PlanItemStatus.PENDING);

        var write = writes.get(1);
        assertThat(write.getTaskId()).isEqualTo("task-1");
        assertThat(write.getGroupId()).isEqualTo("g1#0");
        assertThat(write.getSeq()).isEqualTo(3);
        assertThat(write.getPartial().getPlanUpsert()).hasSize(1);
        assertThat(write.getPartial().getPlanUpsert().get(0).getStatus()).isEqualTo(PlanItemStatus.DONE);
        assertThat(write.getPartial().getToolResultsAdd().get(0).getSummary())
                .contains("result-of-采集");
    }

    @Test
    void failedNodeWritesFailedPlanStatus() {
        var failed = new TestPlanner(new CapturingSession()) {
            @Override
            protected void executeNode(SubTaskNode node) {
                node.setResult("子任务执行失败: boom");
                node.setStatus(PlanItemStatus.FAILED);
            }
        };
        ReflectionTestUtils.setField(failed, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(failed, "taskMemorySession", memorySession);

        failed.generateNext("analystAgent", "分析", 4, null);
        failed.executePendingSubTasks();

        var captor = ArgumentCaptor.forClass(PartitionWrite.class);
        verify(coordinator, times(2)).onStepCompleted(eq(memorySession), captor.capture());
        assertThat(captor.getAllValues().get(1).getPartial().getPlanUpsert().get(0).getStatus())
                .isEqualTo(PlanItemStatus.FAILED);
    }
}
