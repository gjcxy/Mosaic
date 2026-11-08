package com.xtfcg.orchestraresearch.memory.api.working;

import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 任务结束时的结果快照，供记忆晋升使用。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskOutcome {

    private String finalResult;
    /** 只允许 SUCCEEDED / FAILED / CANCELLED。 */
    private TaskStatus status;
    @Builder.Default
    private List<TaskState.ToolResultRef> toolResultRefs = new ArrayList<>();
    @Builder.Default
    private List<EvidenceRef> artifactRefs = new ArrayList<>();
    @Builder.Default
    private List<MemoryCandidate> modelCandidates = new ArrayList<>();
}
