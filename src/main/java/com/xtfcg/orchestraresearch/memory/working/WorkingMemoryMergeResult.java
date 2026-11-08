package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkingMemoryMergeResult {

    private TaskState state;
    @Builder.Default
    private List<OmittedPartition> omittedPartitions = new ArrayList<>();
    @Builder.Default
    private List<String> mergedGroupIds = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OmittedPartition {
        private String groupId;
        private String reason;
    }
}
