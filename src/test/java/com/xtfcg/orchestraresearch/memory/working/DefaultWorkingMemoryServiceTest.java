package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionKey;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.AppendResult;
import com.xtfcg.orchestraresearch.memory.storage.WorkingMemoryPartitionStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultWorkingMemoryServiceTest {

    private WorkingMemoryPartitionStore store;
    private WorkingMemorySnapshotCache cache;
    private WorkingMemoryProperties props;
    private DefaultWorkingMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(WorkingMemoryPartitionStore.class);
        cache = spy(new WorkingMemorySnapshotCache());
        props = new WorkingMemoryProperties();
        service = new DefaultWorkingMemoryService(store, new WorkingMemoryMerger(props), cache, props);
    }

    private static TaskIdentity identity() {
        return TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build();
    }

    private static GroupPartition partition(String groupId, long seq, String writer,
                                            PartialTaskState state) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId(groupId).build())
                .ordinal(0).round(0).writer(writer).seq(seq)
                .status(PartitionStatus.RUNNING).state(state).updatedAt(1L)
                .build();
    }

    @Test
    void startCreatesRootPartition() {
        when(store.find(new PartitionKey("task-1", GroupIdAllocator.ROOT))).thenReturn(Optional.empty());
        when(store.count("task-1")).thenReturn(0);

        var root = service.start(identity(), new PartitionStartRequest(GroupIdAllocator.ROOT, null,
                0, 0, "planner", "调研新能源汽车"));

        assertThat(root.getIdentity().getGroupId()).isEqualTo(GroupIdAllocator.ROOT);
        assertThat(root.getState().getGoal()).isEqualTo("调研新能源汽车");
        assertThat(root.getSeq()).isEqualTo(1);
        assertThat(root.getStatus()).isEqualTo(PartitionStatus.RUNNING);
        verify(store).save(root);
    }

    @Test
    void startRejectsDifferentWriterForSameGroup() {
        when(store.find(new PartitionKey("task-1", "solo#1"))).thenReturn(Optional.of(
                partition("solo#1", 1, "agent-a", PartialTaskState.builder().build())));

        assertThatThrownBy(() -> service.start(identity(),
                new PartitionStartRequest("solo#1", null, 1, 1, "agent-b", "子任务")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("single-writer");
    }

    @Test
    void startIsIdempotentForSameWriter() {
        var existing = partition("solo#1", 1, "agent-a", PartialTaskState.builder().build());
        when(store.find(new PartitionKey("task-1", "solo#1"))).thenReturn(Optional.of(existing));

        var result = service.start(identity(),
                new PartitionStartRequest("solo#1", null, 1, 1, "agent-a", "子任务"));

        assertThat(result).isSameAs(existing);
        verify(store, never()).save(any());
    }

    @Test
    void startEnforcesMaxPartitions() {
        when(store.find(new PartitionKey("task-1", "solo#9"))).thenReturn(Optional.empty());
        props.setMaxPartitions(1);
        when(store.count("task-1")).thenReturn(1);

        assertThatThrownBy(() -> service.start(identity(),
                new PartitionStartRequest("solo#9", null, 9, 1, "agent", "子任务")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("max partitions");
    }

    @Test
    void appendAccumulatesPartialAndInvalidatesCache() {
        var existing = partition("solo#1", 1, "agent-a",
                PartialTaskState.builder().goal("子任务").build());
        when(store.find(new PartitionKey("task-1", "solo#1"))).thenReturn(Optional.of(existing));
        when(store.append(any(), any())).thenReturn(AppendResult.APPLIED);

        var write = PartitionWrite.builder()
                .writeId("w-2").taskId("task-1").groupId("solo#1").seq(2)
                .partial(PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("用中文").source(MemorySource.USER_EXPLICIT).build()))
                        .build())
                .observedAt(2L).build();

        service.append(write);

        var captor = ArgumentCaptor.forClass(GroupPartition.class);
        verify(store).append(eq(write), captor.capture());
        assertThat(captor.getValue().getSeq()).isEqualTo(2);
        assertThat(captor.getValue().getState().getConstraintsAdd()).hasSize(1);
        verify(cache, atLeastOnce()).invalidate("task-1");
    }

    @Test
    void appendMissingPartitionIsIgnored() {
        when(store.find(new PartitionKey("task-1", "solo#1"))).thenReturn(Optional.empty());

        service.append(PartitionWrite.builder()
                .writeId("w-1").taskId("task-1").groupId("solo#1").seq(1)
                .partial(PartialTaskState.builder().build()).observedAt(1L).build());

        verify(store, never()).append(any(), any());
    }

    @Test
    void mergeCachesSnapshotAndAppendInvalidates() {
        var root = partition(GroupIdAllocator.ROOT, 1, "planner",
                PartialTaskState.builder().goal("调研").build());
        when(store.findAll("task-1")).thenReturn(List.of(root));

        assertThat(service.merge("task-1").getGoal()).isEqualTo("调研");
        service.merge("task-1");
        verify(store, times(1)).findAll("task-1");

        when(store.find(new PartitionKey("task-1", "solo#1"))).thenReturn(Optional.of(
                partition("solo#1", 1, "agent-a", PartialTaskState.builder().build())));
        when(store.append(any(), any())).thenReturn(AppendResult.APPLIED);
        service.append(PartitionWrite.builder()
                .writeId("w-2").taskId("task-1").groupId("solo#1").seq(2)
                .partial(PartialTaskState.builder().build()).observedAt(2L).build());

        service.merge("task-1");
        verify(store, times(2)).findAll("task-1");
    }

    @Test
    void finishWritesTerminalPartitionAndIsIdempotent() {
        var root = partition(GroupIdAllocator.ROOT, 1, "planner",
                PartialTaskState.builder().goal("调研").build());
        var preTerminal = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1")
                        .groupId(GroupIdAllocator.TERMINAL).build())
                .ordinal(Integer.MAX_VALUE).round(Integer.MAX_VALUE)
                .writer("system").seq(1).status(PartitionStatus.COMPLETED)
                .state(PartialTaskState.builder().build()).updatedAt(2L).build();
        when(store.find(new PartitionKey("task-1", GroupIdAllocator.TERMINAL))).thenReturn(Optional.empty());
        when(store.findAll("task-1")).thenReturn(List.of(root, preTerminal));

        var first = service.finish(identity(), TaskStatus.SUCCEEDED,
                TaskOutcome.builder().status(TaskStatus.SUCCEEDED).build());

        var captor = ArgumentCaptor.forClass(GroupPartition.class);
        verify(store).save(captor.capture());
        assertThat(captor.getValue().getIdentity().getGroupId()).isEqualTo(GroupIdAllocator.TERMINAL);
        assertThat(captor.getValue().getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(first.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);

        when(store.find(new PartitionKey("task-1", GroupIdAllocator.TERMINAL))).thenReturn(Optional.of(
                captor.getValue()));
        service.finish(identity(), TaskStatus.SUCCEEDED,
                TaskOutcome.builder().status(TaskStatus.SUCCEEDED).build());
        verify(store, times(1)).save(any());
    }

    @Test
    void restoreReturnsEmptyForSucceededAndViewForFailed() {
        var root = partition(GroupIdAllocator.ROOT, 1, "planner",
                PartialTaskState.builder().goal("调研")
                        .planUpsert(List.of(TaskState.PlanItem.builder()
                                .id("p1").agent("researcherAgent").description("采集")
                                .status(PlanItemStatus.FAILED).round(1).ordinal(0).build()))
                        .build());
        var terminal = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1")
                        .groupId(GroupIdAllocator.TERMINAL).build())
                .ordinal(Integer.MAX_VALUE).round(Integer.MAX_VALUE)
                .writer("system").seq(1).status(PartitionStatus.COMPLETED)
                .state(PartialTaskState.builder().build()).updatedAt(2L).build();
        when(store.findAll("task-1")).thenReturn(List.of(root, terminal));

        assertThat(service.restore("task-1")).isEmpty();

        cache.invalidate("task-1");
        var failed = GroupPartition.builder()
                .identity(terminal.getIdentity()).ordinal(Integer.MAX_VALUE).round(Integer.MAX_VALUE)
                .writer("system").seq(1).status(PartitionStatus.FAILED)
                .state(PartialTaskState.builder().build()).updatedAt(3L).build();
        when(store.findAll("task-1")).thenReturn(List.of(root, failed));

        var view = service.restore("task-1");
        assertThat(view).isPresent();
        assertThat(view.get().isFinished()).isFalse();
        assertThat(view.get().getSubTaskChain()).hasSize(1);
    }

    @Test
    void restoreEmptyWhenNoPartitions() {
        when(store.findAll("task-1")).thenReturn(List.of());

        assertThat(service.restore("task-1")).isEmpty();
        assertThat(service.merge("task-1").getStatus()).isEqualTo(TaskStatus.RUNNING);
    }
}
