package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.EntityType;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.api.working.TodoStatus;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemoryMergerTest {

    private final WorkingMemoryProperties props = new WorkingMemoryProperties();
    private final WorkingMemoryMerger merger = new WorkingMemoryMerger(props);

    private static GroupPartition partition(String groupId, int round, int ordinal,
                                            PartialTaskState state) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId(groupId).build())
                .ordinal(ordinal)
                .round(round)
                .writer("agent")
                .seq(1)
                .status(PartitionStatus.RUNNING)
                .state(state)
                .updatedAt(1L + round)
                .build();
    }

    private static GroupPartition terminal(PartitionStatus status) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1")
                        .groupId(GroupIdAllocator.TERMINAL).build())
                .ordinal(Integer.MAX_VALUE)
                .round(Integer.MAX_VALUE)
                .writer("system")
                .seq(1)
                .status(status)
                .state(PartialTaskState.builder().build())
                .updatedAt(100L)
                .build();
    }

    @Test
    void mergeIsOrderIndependent() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("调研新能源汽车").build());
        var child = partition("solo#1", 1, 1,
                PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("用中文").source(MemorySource.USER_EXPLICIT)
                                .observedAt(2L).build()))
                        .rollingSummary("采集完成")
                        .build());

        var forward = merger.merge(List.of(root, child)).getState();
        var reversed = merger.merge(List.of(child, root)).getState();

        assertThat(forward).isEqualTo(reversed);
    }

    @Test
    void goalUsesFirstNonBlankInSortedOrder() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("原始目标").build());
        var child = partition("solo#1", 1, 1,
                PartialTaskState.builder().goal("子任务目标").build());

        var state = merger.merge(List.of(root, child)).getState();

        assertThat(state.getGoal()).isEqualTo("原始目标");
    }

    @Test
    void constraintConflictUsesSourceRank() {
        var low = partition("solo#1", 1, 1,
                PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("英文").source(MemorySource.MODEL_INFERENCE)
                                .observedAt(10L).build()))
                        .build());
        var high = partition("solo#2", 2, 2,
                PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("中文").source(MemorySource.USER_EXPLICIT)
                                .observedAt(1L).build()))
                        .build());

        var state = merger.merge(List.of(low, high)).getState();

        assertThat(state.getConstraints()).extracting(TaskState.Constraint::getText)
                .containsExactly("中文");
    }

    @Test
    void planStatusNeverRegressesAndResultRefTakesLatest() {
        var first = partition("solo#1", 1, 1,
                PartialTaskState.builder().planUpsert(List.of(TaskState.PlanItem.builder()
                        .id("p1").agent("researcherAgent").description("采集")
                        .status(PlanItemStatus.DONE).round(1).ordinal(0)
                        .resultRef("artifact://v1").maxStep(4).groupId("solo#1").build())).build());
        var second = partition("solo#2", 2, 2,
                PartialTaskState.builder().planUpsert(List.of(TaskState.PlanItem.builder()
                        .id("p1").agent("researcherAgent").description("采集")
                        .status(PlanItemStatus.RUNNING).round(1).ordinal(0)
                        .resultRef("artifact://v2").maxStep(5).groupId("solo#2").build())).build());

        var item = merger.merge(List.of(first, second)).getState().getPlan().get(0);

        assertThat(item.getStatus()).isEqualTo(PlanItemStatus.DONE);
        assertThat(item.getResultRef()).isEqualTo("artifact://v2");
        assertThat(item.getMaxStep()).isEqualTo(5);
        assertThat(item.getGroupId()).isEqualTo("solo#1");
    }

    @Test
    void todosApplyTombstones() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().todosUpsert(List.of(
                        TaskState.Todo.builder().id("t1").text("采集").status(TodoStatus.PENDING).build(),
                        TaskState.Todo.builder().id("t2").text("分析").status(TodoStatus.PENDING).build()))
                        .build());
        var child = partition("solo#1", 1, 1,
                PartialTaskState.builder().todosRemove(List.of("t2")).build());

        var state = merger.merge(List.of(root, child)).getState();

        assertThat(state.getTodos()).extracting(TaskState.Todo::getId).containsExactly("t1");
    }

    @Test
    void toolResultsDedupeByStepIdAndCapWithNote() {
        props.setMaxToolResults(2);
        var p1 = partition("solo#1", 1, 1,
                PartialTaskState.builder().toolResultsAdd(List.of(
                        TaskState.ToolResultRef.builder().stepId("s1").summary("a").observedAt(1L).build(),
                        TaskState.ToolResultRef.builder().stepId("s2").summary("b").observedAt(2L).build()))
                        .build());
        var p2 = partition("solo#2", 2, 2,
                PartialTaskState.builder().toolResultsAdd(List.of(
                        TaskState.ToolResultRef.builder().stepId("s2").summary("b2").observedAt(3L).build(),
                        TaskState.ToolResultRef.builder().stepId("s3").summary("c").observedAt(4L).build()))
                        .build());

        var state = merger.merge(List.of(p1, p2)).getState();

        assertThat(state.getToolResults()).extracting(TaskState.ToolResultRef::getStepId)
                .containsExactly("s2", "s3");
        assertThat(state.getRollingSummary()).contains("省略 1 条早期工具结果");
    }

    @Test
    void factsMergeByKeyAndConfidence() {
        var low = partition("solo#1", 1, 1,
                PartialTaskState.builder().factsAdd(List.of(TaskState.Fact.builder()
                        .key("market:size").text("增长 20%").confidence(0.6)
                        .source(MemorySource.VERIFIED_TOOL).observedAt(1L).build())).build());
        var high = partition("solo#2", 2, 2,
                PartialTaskState.builder().factsAdd(List.of(TaskState.Fact.builder()
                        .key("market:size").text("增长 30%").confidence(0.9)
                        .source(MemorySource.VERIFIED_TOOL).observedAt(2L).build())).build());

        var state = merger.merge(List.of(low, high)).getState();

        assertThat(state.getFacts()).extracting(TaskState.Fact::getText)
                .containsExactly("增长 30%");
    }

    @Test
    void entitiesMergeAttributesAndEvidence() {
        var first = partition("solo#1", 1, 1,
                PartialTaskState.builder().entitiesUpsert(List.of(TaskState.Entity.builder()
                        .key("ORG:acme").type(EntityType.ORGANIZATION).name("Acme")
                        .attributes(new java.util.LinkedHashMap<>(java.util.Map.of("ticker", "ACME")))
                        .evidenceRefs(List.of(EvidenceRef.builder().kind(EvidenceKind.REPORT)
                                .ref("r1").observedAt(1L).build()))
                        .confidence(0.8).source(MemorySource.VERIFIED_TOOL)
                        .firstSeenRound(1).updatedAt(1L).build())).build());
        var second = partition("solo#2", 2, 2,
                PartialTaskState.builder().entitiesUpsert(List.of(TaskState.Entity.builder()
                        .key("ORG:acme").type(EntityType.ORGANIZATION).name("Acme Inc")
                        .attributes(new java.util.LinkedHashMap<>(java.util.Map.of(
                                "country", "US", "ticker", "ACME2")))
                        .evidenceRefs(List.of(EvidenceRef.builder().kind(EvidenceKind.TOOL_RESULT)
                                .ref("s1").observedAt(2L).build()))
                        .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                        .firstSeenRound(2).updatedAt(2L).build())).build());

        var entity = merger.merge(List.of(first, second)).getState().getEntities().get(0);

        assertThat(entity.getAttributes()).containsEntry("country", "US");
        assertThat(entity.getAttributes()).containsEntry("ticker", "ACME2");
        assertThat(entity.getEvidenceRefs()).hasSize(2);
        assertThat(entity.getFirstSeenRound()).isEqualTo(1);
    }

    @Test
    void entitiesAreCappedByConfidence() {
        props.setMaxEntities(1);
        var state = merger.merge(List.of(partition("solo#1", 1, 1,
                PartialTaskState.builder().entitiesUpsert(List.of(
                        TaskState.Entity.builder().key("E1").confidence(0.5).build(),
                        TaskState.Entity.builder().key("E2").confidence(0.9).build())).build())))
                .getState();

        assertThat(state.getEntities()).extracting(TaskState.Entity::getKey).containsExactly("E2");
    }

    @Test
    void openQuestionsUnionAndResolve() {
        var p1 = partition("solo#1", 1, 1,
                PartialTaskState.builder()
                        .openQuestionsAdd(List.of("补贴是否延续？", "出口数据？")).build());
        var p2 = partition("solo#2", 2, 2,
                PartialTaskState.builder()
                        .openQuestionsAdd(List.of("竞争格局？"))
                        .resolveQuestions(List.of("出口数据？")).build());

        var state = merger.merge(List.of(p1, p2)).getState();

        assertThat(state.getOpenQuestions()).containsExactly("补贴是否延续？", "竞争格局？");
    }

    @Test
    void terminalPartitionControlsStatus() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("调研").build());

        var succeeded = merger.merge(List.of(root, terminal(PartitionStatus.COMPLETED))).getState();
        var cancelled = merger.merge(List.of(root, terminal(PartitionStatus.CANCELLED))).getState();

        assertThat(succeeded.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(cancelled.getStatus()).isEqualTo(TaskStatus.CANCELLED);
    }

    @Test
    void incompatibleSchemaIsOmitted() {
        var bad = GroupPartition.builder()
                .schemaVersion("999")
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("solo#1").build())
                .ordinal(1).round(1).writer("agent").seq(1)
                .status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("坏数据").build())
                .updatedAt(1L).build();
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("好数据").build());

        var result = merger.merge(List.of(bad, root));

        assertThat(result.getState().getGoal()).isEqualTo("好数据");
        assertThat(result.getOmittedPartitions()).hasSize(1);
        assertThat(result.getOmittedPartitions().get(0).getGroupId()).isEqualTo("solo#1");
    }

    @Test
    void emptyPartitionsReturnsRunningState() {
        var result = merger.merge(List.of());

        assertThat(result.getState().getStatus()).isEqualTo(TaskStatus.RUNNING);
        assertThat(result.getState().getGoal()).isEmpty();
    }
}
