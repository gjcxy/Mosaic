package com.xtfcg.orchestraresearch.memory.working;


import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ResumeViewBuilder {

    private ResumeViewBuilder() {
    }

    public static ResumeView build(TaskState state) {
        var plan = new ArrayList<>(state.getPlan() == null ? List.<TaskState.PlanItem>of() : state.getPlan());
        plan.sort(Comparator
                .comparingInt(TaskState.PlanItem::getRound)
                .thenComparingInt(TaskState.PlanItem::getOrdinal)
                .thenComparing(item -> item.getId() == null ? "" : item.getId()));
        var chain = new ArrayList<ResumeView.SubTaskSnapshot>();
        var executed = 0;
        var stillRunning = true;
        for (var item : plan) {
            var status = toPartitionStatus(item.getStatus());
            chain.add(ResumeView.SubTaskSnapshot.builder()
                    .agent(item.getAgent())
                    .subTask(item.getDescription())
                    .maxStep(item.getMaxStep())
                    .result(item.getResultRef())
                    .groupId(item.getGroupId())
                    .round(item.getRound())
                    .ordinal(item.getOrdinal())
                    .status(status)
                    .build());
            if (stillRunning && status != PartitionStatus.RUNNING) {
                executed++;
            } else {
                stillRunning = false;
            }
        }
        return ResumeView.builder()
                .targetTask(state.getGoal() == null ? "" : state.getGoal())
                .subTaskChain(chain)
                .executedIndex(executed)
                .finished(state.getStatus() == TaskStatus.SUCCEEDED)
                .updatedAt(state.getUpdatedAt())
                .build();
    }

    private static PartitionStatus toPartitionStatus(PlanItemStatus status) {
        if (status == null) {
            return PartitionStatus.RUNNING;
        }
        return switch (status) {
            case PENDING, RUNNING -> PartitionStatus.RUNNING;
            case DONE -> PartitionStatus.COMPLETED;
            case FAILED -> PartitionStatus.FAILED;
            case CANCELLED -> PartitionStatus.CANCELLED;
        };
    }
}
