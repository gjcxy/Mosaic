package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ResumeViewBuilderTest {

    private static TaskState state(TaskStatus status, TaskState.PlanItem... items) {
        return TaskState.builder()
                .goal("调研新能源汽车")
                .plan(List.of(items))
                .status(status)
                .updatedAt(10L)
                .build();
    }

    private static TaskState.PlanItem item(String id, PlanItemStatus status, int ordinal) {
        return TaskState.PlanItem.builder()
                .id(id).agent("researcherAgent").description("子任务" + id)
                .status(status).resultRef("artifact://" + id)
                .round(1).ordinal(ordinal).maxStep(4).groupId("solo#" + ordinal)
                .build();
    }

    @Test
    void partialPlanReportsExecutedPrefix() {
        var view = ResumeViewBuilder.build(state(TaskStatus.RUNNING,
                item("p1", PlanItemStatus.DONE, 0),
                item("p2", PlanItemStatus.RUNNING, 1),
                item("p3", PlanItemStatus.PENDING, 2)));

        assertThat(view.getTargetTask()).isEqualTo("调研新能源汽车");
        assertThat(view.getSubTaskChain()).hasSize(3);
        assertThat(view.getExecutedIndex()).isEqualTo(1);
        assertThat(view.isFinished()).isFalse();
        assertThat(view.getUpdatedAt()).isEqualTo(10L);
        assertThat(view.getSubTaskChain().get(0).getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(view.getSubTaskChain().get(1).getStatus()).isEqualTo(PartitionStatus.RUNNING);
    }

    @Test
    void allDoneFinishedView() {
        var view = ResumeViewBuilder.build(state(TaskStatus.SUCCEEDED,
                item("p1", PlanItemStatus.DONE, 0),
                item("p2", PlanItemStatus.DONE, 1)));

        assertThat(view.getExecutedIndex()).isEqualTo(2);
        assertThat(view.isFinished()).isTrue();
    }

    @Test
    void failedTaskIsNotFinished() {
        var view = ResumeViewBuilder.build(state(TaskStatus.FAILED,
                item("p1", PlanItemStatus.DONE, 0),
                item("p2", PlanItemStatus.FAILED, 1)));

        assertThat(view.getExecutedIndex()).isEqualTo(2);
        assertThat(view.isFinished()).isFalse();
        assertThat(view.getSubTaskChain().get(1).getStatus()).isEqualTo(PartitionStatus.FAILED);
    }

    @Test
    void emptyPlanProducesEmptyChain() {
        var view = ResumeViewBuilder.build(state(TaskStatus.RUNNING));

        assertThat(view.getSubTaskChain()).isEmpty();
        assertThat(view.getExecutedIndex()).isZero();
    }
}
