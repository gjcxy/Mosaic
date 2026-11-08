package com.xtfcg.orchestraresearch.memory.api.working;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 对外恢复视图，由未完成任务的分区派生。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResumeView {

    private String targetTask;
    @Builder.Default
    private List<SubTaskSnapshot> subTaskChain = new ArrayList<>();
    private int executedIndex;
    private boolean finished;
    private long updatedAt;

    /** 恢复视图中的单个子任务快照。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubTaskSnapshot {
        private String agent;
        private String subTask;
        private int maxStep;
        private String result;
        private String groupId;
        private Integer round;
        private Integer ordinal;
        private PartitionStatus status;
    }
}
